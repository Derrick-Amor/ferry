-- ============================================================================
-- 【历史归档，不参与 Flyway 迁移链】
-- ----------------------------------------------------------------------------
-- 这份脚本是 S2 -> S3 的手工升级路径（17 张表 -> 18 张表）。
-- 之所以不放进 db/migration：V1 已经是压平到 S3 的基线，本脚本里的两段
-- UPDATE（status=1 且 result 非空 -> status=2）会在全新库上改写 V2 的种子数据，
-- 让「新装」和「升级」两种路径的结果不一致。
--
-- 什么情况下还用得上：你手上有一份 S3 之前的库、且不能重建。先执行本脚本，
-- 再把 Flyway 的 baseline-version 设到 3 并 baseline-on-migrate=true。
-- 除此之外，直接 `docker compose down -v` 更省事。
-- ============================================================================

-- ============================================================================
-- 渡口 Ferry · S3 模拟面试增量迁移
-- ----------------------------------------------------------------------------
-- 适用对象：已经跑过 S2 版本 schema.sql（17 张表）的库。
-- 执行方式：mysql -u<user> -p <db_name> < db/migration/s3-interview.sql
--
-- 幂等性：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，因此每一步都先用
--   information_schema 判存在，不存在才拼 ALTER 并 PREPARE 执行；
--   已存在则执行 'DO 0'（空语句）。第二次执行必须全部空跑、数据不变。
--
-- 数据分流（顺序不能反）：
--   ① status=1 且 result 非空  -> status=2 + finish_time=create_time（旧代码提交后置 1，实际已完成）
--   ② status=1 且 result 为空  -> status=0（开了会话没答题，收回「待开始」）
--   status=0 / status=2 原样保留；score / result 一律不改（旧口径原值冻结）。
-- ============================================================================
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- ① 建表 ai_interview_turn（不存在才建）
-- ---------------------------------------------------------------------------
SET @t := (SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview_turn');
SET @s := IF(@t = 0,
  'CREATE TABLE `ai_interview_turn` (
     `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT ''轮次ID'',
     `interview_id` bigint unsigned NOT NULL COMMENT ''面试ID'',
     `seq` int NOT NULL COMMENT ''会话内轮次序号，从1递增'',
     `topic` varchar(20) NOT NULL COMMENT ''主题:self_intro/project/tech/match/ask_back'',
     `parent_seq` int DEFAULT NULL COMMENT ''追问指向的主问题seq；NULL表示主问题'',
     `question` text NOT NULL COMMENT ''题干全文'',
     `rubric` json DEFAULT NULL COMMENT ''考察点[{code,point,weight}]，3~4个，weight合计1.0；ask_back为[]'',
     `answer` longtext COMMENT ''回答原文；NULL表示未答'',
     `answer_chars` int NOT NULL DEFAULT ''0'' COMMENT ''去空白后的字数'',
     `answer_time` datetime DEFAULT NULL COMMENT ''提交时间'',
     `ai_reply` mediumtext COMMENT ''仅ask_back：AI依据JD给出的回答'',
     `counted` tinyint NOT NULL DEFAULT ''1'' COMMENT ''1参与评分 0不参与(ask_back恒0)'',
     `voided` tinyint NOT NULL DEFAULT ''0'' COMMENT ''1被“换一题”作废，不进报告'',
     `grade_status` tinyint NOT NULL DEFAULT ''0'' COMMENT ''0未评估 1已评估 2评估失败'',
     `grade_json` json DEFAULT NULL COMMENT ''逐点判定与三维分'',
     `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT ''出题落库时间'',
     PRIMARY KEY (`id`),
     UNIQUE KEY `uk_turn_interview_seq` (`interview_id`,`seq`),
     KEY `idx_turn_interview_grade` (`interview_id`,`grade_status`),
     CONSTRAINT `fk_turn_interview` FOREIGN KEY (`interview_id`)
       REFERENCES `ai_interview` (`id`) ON DELETE CASCADE,
     CONSTRAINT `chk_turn_seq` CHECK (`seq` > 0),
     CONSTRAINT `chk_turn_topic` CHECK (`topic` in (''self_intro'',''project'',''tech'',''match'',''ask_back'')),
     CONSTRAINT `chk_turn_counted` CHECK (`counted` in (0,1)),
     CONSTRAINT `chk_turn_voided` CHECK (`voided` in (0,1)),
     CONSTRAINT `chk_turn_grade_status` CHECK (`grade_status` in (0,1,2)),
     CONSTRAINT `chk_turn_answer_chars` CHECK (`answer_chars` >= 0)
   ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT=''AI面试轮次表''',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ---------------------------------------------------------------------------
-- ② ai_interview 补 6 列（每列一段，模式相同）
-- ---------------------------------------------------------------------------
SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'tech_score');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `tech_score` decimal(5,2) DEFAULT NULL COMMENT ''技术准确度(0~100)'' AFTER `score`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'structure_score');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `structure_score` decimal(5,2) DEFAULT NULL COMMENT ''表达结构(0~100)'' AFTER `tech_score`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'match_score');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `match_score` decimal(5,2) DEFAULT NULL COMMENT ''岗位匹配度(0~100)'' AFTER `structure_score`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'resume_text');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `resume_text` text COMMENT ''学员粘贴的简历原文(≤8000字)'' AFTER `match_score`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'report_json');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `report_json` longtext COMMENT ''v2 报告JSON；非空即新报告'' AFTER `resume_text`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'finish_time');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD COLUMN `finish_time` datetime DEFAULT NULL COMMENT ''报告完成时间'' AFTER `create_time`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ---------------------------------------------------------------------------
-- ③ 补 3 个 CHECK 约束与 1 个索引
-- ---------------------------------------------------------------------------
SET @c := (SELECT COUNT(*) FROM information_schema.table_constraints
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview'
              AND constraint_name = 'chk_ai_interview_tech');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD CONSTRAINT `chk_ai_interview_tech` CHECK (`tech_score` between 0 and 100)',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.table_constraints
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview'
              AND constraint_name = 'chk_ai_interview_structure');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD CONSTRAINT `chk_ai_interview_structure` CHECK (`structure_score` between 0 and 100)',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.table_constraints
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview'
              AND constraint_name = 'chk_ai_interview_match');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD CONSTRAINT `chk_ai_interview_match` CHECK (`match_score` between 0 and 100)',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @c := (SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview'
              AND index_name = 'idx_ai_interview_user_time');
SET @s := IF(@c = 0,
  'ALTER TABLE `ai_interview` ADD INDEX `idx_ai_interview_user_time` (`user_id`,`create_time`)',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ---------------------------------------------------------------------------
-- ④ 外键 fk_ai_interview_job：CASCADE -> RESTRICT（Q4）
--    DROP FOREIGN KEY 不会删索引 idx_ai_interview_job，重建时不要重复建同名索引
-- ---------------------------------------------------------------------------
SET @r := (SELECT delete_rule FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND constraint_name = 'fk_ai_interview_job');
SET @s := IF(@r = 'CASCADE',
  'ALTER TABLE `ai_interview` DROP FOREIGN KEY `fk_ai_interview_job`',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @r := (SELECT delete_rule FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND constraint_name = 'fk_ai_interview_job');
SET @s := IF(@r IS NULL,
  'ALTER TABLE `ai_interview` ADD CONSTRAINT `fk_ai_interview_job` FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ---------------------------------------------------------------------------
-- ⑤ status 列注释对齐三态口径（只在注释不一致时改）
-- ---------------------------------------------------------------------------
SET @cc := (SELECT column_comment FROM information_schema.columns
             WHERE table_schema = DATABASE() AND table_name = 'ai_interview' AND column_name = 'status');
SET @s := IF(@cc <> '0待开始 1进行中 2已完成',
  'ALTER TABLE `ai_interview` MODIFY COLUMN `status` tinyint NOT NULL DEFAULT ''0'' COMMENT ''0待开始 1进行中 2已完成''',
  'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ---------------------------------------------------------------------------
-- ⑥ 先搬完成态：旧代码「提交后置 1」，这些记录实际已经结束
-- ---------------------------------------------------------------------------
UPDATE `ai_interview`
   SET `status` = 2, `finish_time` = `create_time`
 WHERE `status` = 1 AND `result` IS NOT NULL;

-- ---------------------------------------------------------------------------
-- ⑦ 再收空壳：status=1 且从未作答的会话退回「待开始」，不要留下无分无报告的空记录
-- ---------------------------------------------------------------------------
UPDATE `ai_interview` SET `status` = 0 WHERE `status` = 1 AND `result` IS NULL;

-- ---------------------------------------------------------------------------
-- ⑧ 校验输出：迁移后 status 分布。第二次执行时这段结果应与第一次完全相同。
-- ---------------------------------------------------------------------------
SELECT `status`, COUNT(*) AS cnt,
       SUM(`result` IS NULL) AS result_null,
       SUM(`report_json` IS NULL) AS report_null
  FROM `ai_interview` GROUP BY `status` ORDER BY `status`;
