-- ---------------------------------------------------------------------------
-- V2：给 job 补发布者字段，让「谁能下架这个职位」可判定
--
-- 背景：job 只有 company_id，而 company 表没有 user 关联（Company 实体上轮已删），
-- 于是 JobServiceImpl#offline 根本无法判断调用者是否是这个职位的发布者 ——
-- 任意登录讲师都能对别人的职位挂一条待审下架申请。
--
-- 为什么不改 V1：V1 已作为 Flyway 基线执行过，改一个字节校验和就全部对不上，
-- 所有已部署的库都起不来。只能追加迁移。
-- ---------------------------------------------------------------------------

ALTER TABLE `job`
  ADD COLUMN `publisher_id` bigint unsigned DEFAULT NULL COMMENT '发布者 user.id；NULL 表示迁移前的历史数据' AFTER `company_id`,
  ADD KEY `idx_job_publisher` (`publisher_id`),
  ADD CONSTRAINT `fk_job_publisher` FOREIGN KEY (`publisher_id`) REFERENCES `user` (`id`) ON DELETE SET NULL;

-- 历史数据回填，分两步走，优先取真实来源：

-- 第一步：走过「职位上架申请」(apply_type=2) 的职位，申请人就是发布者。
-- 这一步能覆盖 QA 期间由讲师/管理员临时创建的职位，比一律按企业账号回填更准。
UPDATE `job` j
SET j.`publisher_id` = (
  SELECT a.`applicant_id`
  FROM `apply` a
  WHERE a.`apply_type` = 2 AND a.`target_id` = j.`id`
  ORDER BY a.`id` ASC
  LIMIT 1
)
WHERE j.`publisher_id` IS NULL;

-- 第二步：没有申请记录的（种子里的 50 个职位属于这种情况）统一归企业账号 company01。
-- 种子约定系统里只有一个 role=1 的企业账号，所以这是唯一合理的归属。
-- 用子查询取 id，不硬编码数字：换环境时 user.id 可能不同。
UPDATE `job`
SET `publisher_id` = (SELECT `id` FROM `user` WHERE `username` = 'company01')
WHERE `publisher_id` IS NULL;
