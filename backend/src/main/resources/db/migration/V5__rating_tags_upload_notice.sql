-- ============================================================================
-- V5：新能力批（B3）—— 课程评价 / 多值标签 / 站内通知 / 评分改聚合值
-- ----------------------------------------------------------------------------
-- 对应需求：S-1（评分与评价）、T-1（技术体系/方向多选，载体本批就位、UI 在 B4）、
--          A-1（下架通知）、A-2（软删后通知已购学员）
-- 依赖：V4 的 user_course（「只能已购学员评」靠它判定）与 deleted 软删列。
-- 幂等：建表按「不存在才建」处理成本高且无收益（Flyway 保证只跑一次）；
--       数据回填全部写成 INSERT ... WHERE NOT EXISTS / 全量 UPDATE，可重复执行。
-- ============================================================================

SET NAMES utf8mb4;

-- ===========================================================================
-- 一、course.rating 改为聚合值（不再手写）
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 1.1 先把列改成可空
-- V1 是 NOT NULL DEFAULT '0.0'，语义是「没评分就是 0 分」——这正是
-- 「详情页永远显示评分 0.0」的根因。PRD 要求无评价时 rating = NULL，
-- 前端据此渲染「暂无评分」。
-- chk_course_rating CHECK (rating between 0 and 5) 不用动：
-- MySQL 的 CHECK 对 NULL 求值为 UNKNOWN，视为不违反。
-- ---------------------------------------------------------------------------
ALTER TABLE `course`
  MODIFY COLUMN `rating` decimal(2,1) DEFAULT NULL COMMENT '评分聚合值=round(avg(score),1);NULL表示暂无评分';

-- ---------------------------------------------------------------------------
-- 1.2 增加评价数快照列
-- 由评价表聚合写入，与 rating 同一次更新。加列是为了列表页不必对每条课程
-- 再查一次 COUNT（6 门课无所谓，200 门课就是 200 次查询）。
-- ---------------------------------------------------------------------------
ALTER TABLE `course`
  ADD COLUMN `review_count` int unsigned NOT NULL DEFAULT '0' COMMENT '评价条数快照(由course_review聚合)' AFTER `rating`;

-- ===========================================================================
-- 二、course_review：一人一课一条，可改不可增
-- ===========================================================================
CREATE TABLE `course_review` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint unsigned NOT NULL COMMENT '评价人ID',
  `course_id` bigint unsigned NOT NULL COMMENT '课程ID',
  `score` tinyint NOT NULL COMMENT '星级评分:1~5',
  `content` varchar(500) DEFAULT NULL COMMENT '文字评论(≤500字)',
  `anonymous` tinyint NOT NULL DEFAULT '0' COMMENT '匿名:0否 1是(仅隐藏昵称,评分照算)',
  `deleted` tinyint NOT NULL DEFAULT '0' COMMENT '软删标记:0有效 1已隐藏(本批无删除入口,预留)',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次评价时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_course_review_user_course` (`user_id`,`course_id`),
  KEY `idx_course_review_course` (`course_id`,`deleted`,`create_time`),
  KEY `fk_course_review_user` (`user_id`),
  CONSTRAINT `fk_course_review_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_course_review_course` FOREIGN KEY (`course_id`) REFERENCES `course` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_course_review_score` CHECK (`score` BETWEEN 1 AND 5),
  CONSTRAINT `chk_course_review_anonymous` CHECK (`anonymous` IN (0,1)),
  CONSTRAINT `chk_course_review_deleted` CHECK (`deleted` IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='课程评价表(一人一课一条,可改不可增)';

-- 唯一键不含 deleted：一人一课终身唯一，重复提交走 UPDATE（PRD §8.2）。
-- 「一个账号两条评价」在数据库层就被挡住，不依赖服务层的「先查再插」。

-- ---------------------------------------------------------------------------
-- 2.2 清掉种子里的假评分（必须在 course_review 建好之后执行）
-- 实测 6 门课的 rating 是 4.5~4.9，但全库零条评价记录——这些数字是编的。
-- PRD §1.4 明确「历史假数据不做美化，直接重算成真实值」。
-- 全量重算：没有评价的课程 rating 落 NULL（而不是 0.0），review_count 落 0。
-- 天然幂等，可重复执行。
-- ---------------------------------------------------------------------------
UPDATE `course` c
LEFT JOIN (
  SELECT `course_id`, ROUND(AVG(`score`), 1) AS `avg_score`, COUNT(*) AS `cnt`
  FROM `course_review`
  WHERE `deleted` = 0
  GROUP BY `course_id`
) r ON r.`course_id` = c.`id`
SET c.`rating` = r.`avg_score`,
    c.`review_count` = COALESCE(r.`cnt`, 0);

-- ===========================================================================
-- 三、course_tag：技术体系 / 技术方向的多值载体
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 3.1 表定义
-- course.tech_system 是 varchar(50) 单值，装不下「Java + Python + 前端」。
-- 14 个体系全选约 60 字符，正好溢出——所以必须换载体，不能靠加宽列硬扛。
-- tag_type 区分两类标签：system(技术体系) / direction(技术方向)。
-- ---------------------------------------------------------------------------
CREATE TABLE `course_tag` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `course_id` bigint unsigned NOT NULL COMMENT '课程ID',
  `tag_type` varchar(16) NOT NULL COMMENT '标签类型:system技术体系 direction技术方向',
  `tag_value` varchar(50) NOT NULL COMMENT '标签值(取自后端下发的清单)',
  `sort_no` int NOT NULL DEFAULT '0' COMMENT '展示顺序(按提交顺序)',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_course_tag` (`course_id`,`tag_type`,`tag_value`),
  KEY `idx_course_tag_type_value` (`tag_type`,`tag_value`),
  KEY `fk_course_tag_course` (`course_id`),
  CONSTRAINT `fk_course_tag_course` FOREIGN KEY (`course_id`) REFERENCES `course` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_course_tag_type` CHECK (`tag_type` IN ('system','direction'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='课程标签表(技术体系/技术方向多选载体)';

-- 唯一键 (course_id, tag_type, tag_value) 保证「同一标签重复提交不重复落库」（A-T1-6）；
-- 筛选索引 (tag_type, tag_value) 让「按标签找课」走索引而不是扫全表。

-- ---------------------------------------------------------------------------
-- 3.2 回填：把现有单值列转成一条标签
-- 不回填的话，B3 上线当天所有「按技术体系筛选」都会返回空列表。
-- INSERT ... WHERE NOT EXISTS 保证可重复执行。
-- ---------------------------------------------------------------------------
INSERT INTO `course_tag` (`course_id`,`tag_type`,`tag_value`,`sort_no`)
SELECT c.`id`, 'system', TRIM(c.`tech_system`), 1
FROM `course` c
WHERE c.`tech_system` IS NOT NULL AND TRIM(c.`tech_system`) <> ''
  AND NOT EXISTS (
    SELECT 1 FROM `course_tag` t
    WHERE t.`course_id` = c.`id` AND t.`tag_type` = 'system' AND t.`tag_value` = TRIM(c.`tech_system`)
  );

INSERT INTO `course_tag` (`course_id`,`tag_type`,`tag_value`,`sort_no`)
SELECT c.`id`, 'direction', TRIM(c.`tech_direction`), 1
FROM `course` c
WHERE c.`tech_direction` IS NOT NULL AND TRIM(c.`tech_direction`) <> ''
  AND NOT EXISTS (
    SELECT 1 FROM `course_tag` t
    WHERE t.`course_id` = c.`id` AND t.`tag_type` = 'direction' AND t.`tag_value` = TRIM(c.`tech_direction`)
  );

-- 旧列 course.tech_system / tech_direction 本批保留「只读 + 双写」：
-- 前端筛选已切到 course_tag（A-T1-5 要求只在旧列有值、新标签为空的课程不返回），
-- 旧列留到所有读路径确认不再引用后再单独迁移下线。

-- ===========================================================================
-- 四、notification：站内消息（列表 + 未读数）
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 4.1 表定义
-- 只做站内，不做邮件/短信/推送。一人一条，触发点见 PRD §5.4（N1~N5）。
-- ---------------------------------------------------------------------------
CREATE TABLE `notification` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint unsigned NOT NULL COMMENT '收件人ID',
  `type` varchar(32) NOT NULL COMMENT '类型:course_offline job_offline course_deleted job_deleted apply_approved apply_rejected course_closed job_closed role_review',
  `title` varchar(100) NOT NULL COMMENT '标题',
  `content` varchar(500) NOT NULL COMMENT '正文(必须含对象名与理由)',
  `biz_type` varchar(16) DEFAULT NULL COMMENT '关联对象类型:course job apply user',
  `biz_id` bigint unsigned DEFAULT NULL COMMENT '关联对象ID(多态,不加外键)',
  `read_flag` tinyint NOT NULL DEFAULT '0' COMMENT '是否已读:0未读 1已读',
  `read_time` datetime DEFAULT NULL COMMENT '读取时间',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发送时间',
  PRIMARY KEY (`id`),
  KEY `idx_notification_user_read` (`user_id`,`read_flag`),
  KEY `idx_notification_user_time` (`user_id`,`create_time`),
  CONSTRAINT `fk_notification_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_notification_read` CHECK (`read_flag` IN (0,1)),
  CONSTRAINT `chk_notification_type` CHECK (`type` IN (
    'course_offline','job_offline','course_deleted','job_deleted',
    'apply_approved','apply_rejected','course_closed','job_closed','role_review'
  ))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站内通知表';

-- 列名用 read_flag 而不是 read：read 是 MySQL 关键字，反引号漏一次就是语法错误，
-- 而且 MyBatis-Plus 的 lambda 列名解析对关键字不友好。
-- type 上保留 CHECK（与 V1 的 status/topic 风格一致）：类型清单是封闭枚举，
-- 新增类型必须走迁移，避免前端出现未知 type 时静默丢消息。
