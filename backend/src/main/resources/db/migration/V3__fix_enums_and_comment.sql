-- ============================================================================
-- V3：止血批（B1）—— 放宽课程类型枚举 + 修正 is_free 列注释
-- ----------------------------------------------------------------------------
-- 本迁移只改「结构约束」与「列注释」，**不改任何业务数据**。
-- 对应需求：T-4（课程类型八选六必炸）、X-3（is_free 注释与代码相反）
--
-- 为什么不能改 V1：Flyway 按文件全文计算校验和，V1/V2 改一个字节，
-- 所有已部署库启动即 Validate failed: checksum mismatch，四个容器连环 down。
-- 所以这里只做 ADD / DROP CHECK / MODIFY COLUMN COMMENT 三种动作。
--
-- MySQL 8 的 CHECK 约束不支持 DROP ... IF EXISTS，为了「重复执行不报错」
-- （人工在快照上重放、或有人手工删过约束），用 information_schema 做条件化。
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1) chk_course_type：1~2 → 1~8
--
-- V1 里是 CHECK (course_type in (1,2))，而前端 utils/options.js 有 8 个选项
-- （1理论 2实训 3认证 4实战项目 5公开课 6直播课 7企业内训 8竞赛训练）。
-- 选 3~8 任一即 CHECK 违反 → 落到 GlobalExceptionHandler 兜底 → 500「系统异常」，
-- 讲师发布课程的主路径被堵死 6/8。
--
-- 必须先 DROP 再 ADD：MySQL 8 不支持 ALTER ... MODIFY CHECK，
-- 同名约束不先删会报 Duplicate check constraint name。
-- ---------------------------------------------------------------------------
SET @has_chk_course_type := (
  SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
  WHERE CONSTRAINT_SCHEMA = DATABASE()
    AND TABLE_NAME = 'course'
    AND CONSTRAINT_NAME = 'chk_course_type'
    AND CONSTRAINT_TYPE = 'CHECK'
);
SET @sql := IF(@has_chk_course_type > 0,
  'ALTER TABLE `course` DROP CHECK `chk_course_type`',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

ALTER TABLE `course`
  ADD CONSTRAINT `chk_course_type`
  CHECK (`course_type` BETWEEN 1 AND 8);

-- ---------------------------------------------------------------------------
-- 2) course.is_free 列注释：V1 写的是「0免费 1付费」，与代码相反
--
-- 代码口径（CourseServiceImpl.canStudy / 种子数据 / 前端「免费」按钮）统一是
-- 1 = 免费，0 = 付费。V1 第 117 行的注释是错的，且当时只改了数据没改注释。
--
-- ⚠️ 只改 COMMENT，**不动数据、不动类型、不动默认值、不动 CHECK**。
--    保留 chk_course_free CHECK (is_free in (0,1)) 不动：它正是
--    「isFree=2 不再落库」的兜底；A-T4-5 要求的 400 文案由代码层入口校验给出
--    （约束违反的文案由 X-2 的 DataIntegrityViolationException 处理器兜底）。
-- ---------------------------------------------------------------------------
ALTER TABLE `course`
  MODIFY COLUMN `is_free` tinyint NOT NULL DEFAULT '0' COMMENT '1免费 0付费';

-- ---------------------------------------------------------------------------
-- 3) chk_course_free 自愈：存在则不动，缺失则补回
--
-- 这条约束是「isFree=2 被数据库挡住」的最后一道闸（A-T4-5 的服务端兜底）。
-- 若某环境被手工删过，这里补回来，避免「isFree=2 又能写进库」且无人发现。
-- ---------------------------------------------------------------------------
SET @has_chk_course_free := (
  SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
  WHERE CONSTRAINT_SCHEMA = DATABASE()
    AND TABLE_NAME = 'course'
    AND CONSTRAINT_NAME = 'chk_course_free'
    AND CONSTRAINT_TYPE = 'CHECK'
);
SET @sql2 := IF(@has_chk_course_free = 0,
  'ALTER TABLE `course` ADD CONSTRAINT `chk_course_free` CHECK (`is_free` IN (0,1))',
  'DO 0');
PREPARE stmt2 FROM @sql2; EXECUTE stmt2; DEALLOCATE PREPARE stmt2;
