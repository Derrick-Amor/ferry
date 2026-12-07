-- ============================================================================
-- V6：架构批（B4）—— 企业独立成角色（enterprise 表 + user.role=3）
-- ----------------------------------------------------------------------------
-- 对应需求：T-5（讲师与企业共用一个 role=1，菜单与接口互相串台）
-- 依赖：V5 的 notification（分流结果要给管理员发待确认通知）
--
-- role 语义（本迁移之后固定）：
--   0 学生 / 1 讲师 / 2 管理员 / 3 企业
-- 不再存在「讲师/企业」合并态。
-- ============================================================================

SET NAMES utf8mb4;

-- ===========================================================================
-- 一、enterprise：企业资料表（与 user 一对一）
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 1.1 表定义
-- 为什么新建而不是复用 company：company 是「职位的公司信息」（job.company_id 指它，
-- 一个公司可有多条职位、也可能没有企业账号），语义是招聘主体档案；
-- enterprise 是「谁在用这个账号招聘」，语义是账号档案。两者混一张表会让
-- 「一个账号管多家公司」和「一家公司多个账号」都表达不出来。
-- company_id 是可选桥接列：把企业账号绑定到已存在的 company 行，
-- 让历史 50 条职位的归属不变（job.company_id 一律不动）。
-- ---------------------------------------------------------------------------
CREATE TABLE `enterprise` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '企业ID',
  `user_id` bigint unsigned NOT NULL COMMENT '账号ID(role=3)',
  `company_id` bigint unsigned DEFAULT NULL COMMENT '关联公司ID(桥接company,可为空)',
  `enterprise_name` varchar(100) NOT NULL COMMENT '企业名称',
  `industry` varchar(50) DEFAULT NULL COMMENT '行业',
  `scale` varchar(20) DEFAULT NULL COMMENT '规模',
  `address` varchar(255) DEFAULT NULL COMMENT '地址',
  `logo` varchar(255) DEFAULT NULL COMMENT '企业Logo',
  `contact_person` varchar(50) DEFAULT NULL COMMENT '联系人',
  `contact_phone` varchar(20) DEFAULT NULL COMMENT '联系电话',
  `description` varchar(1000) DEFAULT NULL COMMENT '企业简介',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_enterprise_user` (`user_id`),
  KEY `idx_enterprise_company` (`company_id`),
  KEY `idx_enterprise_name` (`enterprise_name`),
  CONSTRAINT `fk_enterprise_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_enterprise_company` FOREIGN KEY (`company_id`) REFERENCES `company` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业资料表(user.role=3 的账号档案)';

-- uk_enterprise_user：一个账号只能是一家企业，反过来不限制（同一家公司可以有
-- 多个招聘账号——现实里 HR 离职换人很常见，用 company_id 复用同一家 company）。

-- ===========================================================================
-- 二、user.role 放宽到 0~3
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 2.1 先放约束，再改数据
-- chk_user_role 原本是 CHECK (role in (0,1,2))，不放宽的话下一步 role=3 会被挡住。
-- 仍按「先 DROP CHECK 再 ADD CHECK」（MySQL 8 不支持 MODIFY CHECK）。
-- 同样用 information_schema 条件化，保证在被人手工改过的库上也能跑。
-- ---------------------------------------------------------------------------
SET @has_chk_user_role := (
  SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
  WHERE CONSTRAINT_SCHEMA = DATABASE()
    AND TABLE_NAME = 'user'
    AND CONSTRAINT_NAME = 'chk_user_role'
    AND CONSTRAINT_TYPE = 'CHECK'
);
SET @sql := IF(@has_chk_user_role > 0,
  'ALTER TABLE `user` DROP CHECK `chk_user_role`',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

ALTER TABLE `user`
  MODIFY COLUMN `role` tinyint NOT NULL DEFAULT '0' COMMENT '角色:0学生 1讲师 2管理员 3企业',
  ADD CONSTRAINT `chk_user_role` CHECK (`role` IN (0,1,2,3));

-- ===========================================================================
-- 三、存量 role=1 账号按证据分流
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 3.1 判定规则（PRD §5.5，唯一的二分口径）
--   有课程（course.teacher_id 命中）        → 讲师 1
--   无课程但发布过职位（job.publisher_id）  → 企业 3
--   两者都有                                → 保留讲师 1，并发一条 role_review 给管理员
--   两者都没有                              → 保留讲师 1（原语义默认值，不动）
--
-- 实测基线：teacher01(2)/teacher02(3) 只有课，company01(4) 只有 50 条职位，
-- 所以本段在当前库上是「company01 → 3、其余不动」，无歧义账号。
-- ---------------------------------------------------------------------------

-- 3.1.1 给「有职位发布记录」的 role=1 账号建企业档案
-- 企业名优先取该公司名，其次昵称，最后登录名——保证 NOT NULL 成立。
INSERT INTO `enterprise` (`user_id`,`company_id`,`enterprise_name`,`industry`,`scale`,`address`,`logo`,`contact_phone`,`create_time`,`update_time`)
SELECT u.`id`,
       j.`company_id`,
       COALESCE(co.`company_name`, NULLIF(u.`nickname`, ''), u.`username`),
       co.`industry`,
       co.`scale`,
       co.`address`,
       co.`logo`,
       u.`phone`,
       NOW(),
       NOW()
FROM `user` u
JOIN (
  SELECT `publisher_id`, MIN(`company_id`) AS `company_id`
  FROM `job`
  WHERE `publisher_id` IS NOT NULL
  GROUP BY `publisher_id`
) j ON j.`publisher_id` = u.`id`
LEFT JOIN `company` co ON co.`id` = j.`company_id`
WHERE u.`role` = 1
  AND NOT EXISTS (SELECT 1 FROM `enterprise` e WHERE e.`user_id` = u.`id`);

-- 3.1.2 分流：无课程、有职位 → role=3
UPDATE `user` u
SET u.`role` = 3
WHERE u.`role` = 1
  AND EXISTS (SELECT 1 FROM `job` j WHERE j.`publisher_id` = u.`id`)
  AND NOT EXISTS (SELECT 1 FROM `course` c WHERE c.`teacher_id` = u.`id`);

-- 3.1.3 两者都有的账号：保留讲师，并发一条待确认通知给所有管理员
-- 不允许一个账号两用（PRD §5.5），但也不静默丢数据——把判断留给人。
INSERT INTO `notification` (`user_id`,`type`,`title`,`content`,`biz_type`,`biz_id`,`read_flag`,`create_time`)
SELECT a.`id`,
       'role_review',
       '待确认：账号角色需要人工二分',
       CONCAT('账号 ', u.`username`, ' 同时存在课程与职位发布记录，已按讲师保留。请确认其真实身份（讲师或企业）并手工调整。'),
       'user',
       u.`id`,
       0,
       NOW()
FROM `user` u
JOIN `user` a ON a.`role` = 2
WHERE u.`role` = 1
  AND EXISTS (SELECT 1 FROM `job` j WHERE j.`publisher_id` = u.`id`)
  AND EXISTS (SELECT 1 FROM `course` c WHERE c.`teacher_id` = u.`id`)
  AND NOT EXISTS (
    SELECT 1 FROM `notification` n
    WHERE n.`user_id` = a.`id` AND n.`type` = 'role_review' AND n.`biz_id` = u.`id`
  );

-- ---------------------------------------------------------------------------
-- 3.2 收尾自检（只读）
-- 迁移后应当满足：没有任何 role=1 账号同时拥有课程与职位发布记录之外的异常，
-- 且 role=3 账号都有一条 enterprise 档案。这两句只打印计数，不改数据。
-- ---------------------------------------------------------------------------
SELECT
  (SELECT COUNT(*) FROM `user` WHERE `role` = 3)                                   AS `role3_cnt`,
  (SELECT COUNT(*) FROM `user` u WHERE u.`role` = 3
     AND NOT EXISTS (SELECT 1 FROM `enterprise` e WHERE e.`user_id` = u.`id`))       AS `role3_without_enterprise`,
  (SELECT COUNT(*) FROM `user` u WHERE u.`role` = 1
     AND EXISTS (SELECT 1 FROM `job` j WHERE j.`publisher_id` = u.`id`))            AS `role1_with_jobs`;
