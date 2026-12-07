-- ============================================================================
-- V4：数据正确批（B2）—— 学习权真相源 / 逐章进度 / 软删列 / 报名数重算
-- ----------------------------------------------------------------------------
-- 对应需求：S-2（报名人数可算）、S-3（时长单位）、S-4（逐章进度）、
--          S-5 切换真相源（B1 用订单判定 → B2 起用 user_course）
-- 批次铁律：
--   * enroll_count 只能由「全量重算」写，禁止任何 +1 / -1；本迁移最后一段就是重算。
--   * 软删的唯一键不含 deleted：(user_id, course_id) 唯一，重新获得 = 把 deleted 翻回 0，
--     不是再插一行（否则表里会堆历史行，且删除第二次会撞唯一键）。
--   * 本迁移可重复执行：所有回填都是 INSERT ... WHERE NOT EXISTS / 全量 UPDATE。
-- ============================================================================

SET NAMES utf8mb4;

-- ===========================================================================
-- 一、course / job 增加软删列
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 1.1 course.deleted
-- 为什么需要：A-2 要求「下架的东西能删掉但不物理删除」——已购学员仍要看到
-- 「已停开」并保留学习记录；物理删会连带 course_chapter（ON DELETE CASCADE）
-- 把学员进度一并抹掉。
-- ---------------------------------------------------------------------------
ALTER TABLE `course`
  ADD COLUMN `deleted` tinyint NOT NULL DEFAULT '0' COMMENT '软删标记:0正常 1已删除(不物理删,已购仍可见)' AFTER `status`,
  ADD KEY `idx_course_visible` (`deleted`,`status`,`list_time`),
  ADD KEY `idx_course_deleted` (`deleted`),
  ADD CONSTRAINT `chk_course_deleted` CHECK (`deleted` IN (0,1));

-- ---------------------------------------------------------------------------
-- 1.2 job.deleted
-- 同理：E-1（职位关闭后候选人只读，含软删）与 A-2（职位可恢复）都要它。
-- 老索引 idx_job_status / idx_job_list_time 保留不删：没有收益，且少一次锁。
-- ---------------------------------------------------------------------------
ALTER TABLE `job`
  ADD COLUMN `deleted` tinyint NOT NULL DEFAULT '0' COMMENT '软删标记:0正常 1已删除(不物理删)' AFTER `status`,
  ADD KEY `idx_job_visible` (`deleted`,`status`,`list_time`),
  ADD KEY `idx_job_deleted` (`deleted`),
  ADD CONSTRAINT `chk_job_deleted` CHECK (`deleted` IN (0,1));

-- ---------------------------------------------------------------------------
-- 1.3 study_record 增加「课程学完时间」
-- PRD §5.2：是否学完用「已完成时间非空」判定，而不是 progress == 100
-- （讲师后来加了新章节，progress 会被重算成 66.67，但「曾经学完」这个事实不能回退）。
-- ---------------------------------------------------------------------------
ALTER TABLE `study_record`
  ADD COLUMN `finish_time` datetime DEFAULT NULL COMMENT '课程学完时间(首次达100.00写入,不回退)' AFTER `last_time`;

-- ===========================================================================
-- 二、user_course：「已购 / 已开通」的唯一真相源
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 2.1 表定义
-- 一行 = 一份学习权。产生途径只有三种（source）：
--   order 订单支付成功（order_id 指向来源订单，便于对账）
--   free  免费课首次开通学习
--   grant 管理员授予（补偿 / 活动 / 迁移修正）
-- 其它任何路径都不许写这张表。
-- ---------------------------------------------------------------------------
CREATE TABLE `user_course` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint unsigned NOT NULL COMMENT '用户ID',
  `course_id` bigint unsigned NOT NULL COMMENT '课程ID',
  `source` varchar(16) NOT NULL COMMENT '获取途径:order订单支付 free免费课开通 grant管理员授予',
  `order_id` bigint unsigned DEFAULT NULL COMMENT '来源订单ID(仅source=order时有值)',
  `grant_reason` varchar(200) DEFAULT NULL COMMENT '授予/迁移说明(仅source=grant时有值)',
  `deleted` tinyint NOT NULL DEFAULT '0' COMMENT '软删标记:0有效 1已退课/已退款(保留痕迹)',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '获得时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_course` (`user_id`,`course_id`),
  KEY `idx_user_course_course` (`course_id`,`deleted`),
  KEY `fk_user_course_order` (`order_id`),
  CONSTRAINT `fk_user_course_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_user_course_course` FOREIGN KEY (`course_id`) REFERENCES `course` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_user_course_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`id`) ON DELETE SET NULL,
  CONSTRAINT `chk_user_course_source` CHECK (`source` IN ('order','free','grant')),
  CONSTRAINT `chk_user_course_deleted` CHECK (`deleted` IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户课程学习权表(已购/已开通的唯一真相源)';

-- ---------------------------------------------------------------------------
-- 2.2 回填①：已支付订单明细 → source=order
-- 全量、幂等：WHERE NOT EXISTS 决定「插过的不会再插」。
-- ONLY_FULL_GROUP_BY 下允许字面量与 NOW()，但为了可读性仍把聚合写全。
-- ---------------------------------------------------------------------------
INSERT INTO `user_course` (`user_id`,`course_id`,`source`,`order_id`,`create_time`,`update_time`,`deleted`)
SELECT t.`user_id`, t.`course_id`, 'order', t.`order_id`, t.`paid_at`, NOW(), 0
FROM (
  SELECT o.`user_id`                       AS `user_id`,
         oi.`course_id`                    AS `course_id`,
         MIN(o.`id`)                       AS `order_id`,
         COALESCE(MIN(o.`pay_time`), NOW()) AS `paid_at`
  FROM `orders` o
  JOIN `order_item` oi ON oi.`order_id` = o.`id`
  WHERE o.`status` = 1
  GROUP BY o.`user_id`, oi.`course_id`
) t
WHERE NOT EXISTS (
  SELECT 1 FROM `user_course` uc
  WHERE uc.`user_id` = t.`user_id` AND uc.`course_id` = t.`course_id`
);

-- ---------------------------------------------------------------------------
-- 2.3 回填②：免费课 + 已有学习记录 → source=free
-- PRD §5.1：免费课「首次进入学习」即开通；历史上的 study_record 就是那次进入的证据。
-- 不按「浏览过详情」回填，否则会把只看了一眼的访客算成报名。
-- ---------------------------------------------------------------------------
INSERT INTO `user_course` (`user_id`,`course_id`,`source`,`create_time`,`update_time`,`deleted`)
SELECT sr.`user_id`, sr.`course_id`, 'free', COALESCE(sr.`last_time`, NOW()), NOW(), 0
FROM `study_record` sr
JOIN `course` c ON c.`id` = sr.`course_id`
WHERE c.`is_free` = 1
  AND NOT EXISTS (
    SELECT 1 FROM `user_course` uc
    WHERE uc.`user_id` = sr.`user_id` AND uc.`course_id` = sr.`course_id`
  );

-- ---------------------------------------------------------------------------
-- 2.4 回填③：有学习记录但既无已支付订单、也不是免费课 → source=grant
--
-- 这一步是**有意的数据保全**，不是兜底凑数：
-- 实测基线里 student02(id=6) 对 course 3 有 35.50% 的 study_record，
-- 但其订单 ORD20260116110000002 状态是 0（待支付）。若严格只认已支付订单，
-- 该学员的「我的课程」会凭空少一门，且进度记录变成孤儿。
-- 按 PRD 铁律「不静默丢数据」，这里补一行授予并写清理由，管理员可在后台审计。
-- 如业务上要严格只认订单，删除本段即可，其余段落不依赖它。
-- ---------------------------------------------------------------------------
INSERT INTO `user_course` (`user_id`,`course_id`,`source`,`grant_reason`,`create_time`,`update_time`,`deleted`)
SELECT sr.`user_id`, sr.`course_id`, 'grant',
       '迁移修正:存在历史学习记录但无已支付订单,按授予保留学习权待人工复核',
       COALESCE(sr.`last_time`, NOW()), NOW(), 0
FROM `study_record` sr
WHERE NOT EXISTS (
  SELECT 1 FROM `user_course` uc
  WHERE uc.`user_id` = sr.`user_id` AND uc.`course_id` = sr.`course_id`
);

-- ---------------------------------------------------------------------------
-- 2.5 复活式写入：把软删过的行翻回来（首次执行无行可改，为幂等而写）
-- 语义见 PRD §8.2：唯一键不含 deleted，重复获得只能 UPDATE 不能 INSERT。
-- ---------------------------------------------------------------------------
UPDATE `user_course` SET `deleted` = 0 WHERE `deleted` <> 0;

-- ===========================================================================
-- 三、study_chapter_progress：逐章播放位置 + 完成标记
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 3.1 表定义
-- 完成判定（PRD §5.2，唯一口径）：有视频的章节，历史最大播放位置 / 章节时长 >= 0.9；
-- 无视频章节（图文/实验）由学员手动标记完成。
-- ---------------------------------------------------------------------------
CREATE TABLE `study_chapter_progress` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint unsigned NOT NULL COMMENT '用户ID',
  `course_id` bigint unsigned NOT NULL COMMENT '课程ID(冗余,便于按课程聚合与重算)',
  `chapter_id` bigint unsigned NOT NULL COMMENT '章节ID',
  `max_position` int unsigned NOT NULL DEFAULT '0' COMMENT '历史最大播放位置(秒),单调不减',
  `duration` int unsigned NOT NULL DEFAULT '0' COMMENT '上报时章节总时长(秒),用于算90%阈值',
  `completed` tinyint NOT NULL DEFAULT '0' COMMENT '是否完成:0未完成 1已完成(单向,不回退)',
  `completed_time` datetime DEFAULT NULL COMMENT '完成时间',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次上报时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_scp_user_chapter` (`user_id`,`chapter_id`),
  KEY `idx_scp_course_user` (`course_id`,`user_id`,`completed`),
  KEY `fk_scp_chapter` (`chapter_id`),
  KEY `fk_scp_user` (`user_id`),
  CONSTRAINT `fk_scp_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_scp_chapter` FOREIGN KEY (`chapter_id`) REFERENCES `course_chapter` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_scp_completed` CHECK (`completed` IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户逐章学习进度表(播放位置与完成标记)';

-- 说明：course_id 刻意**不**加外键。章节删除时由 fk_scp_chapter 级联，路径唯一；
-- 再加一条指向 course 的外键会让「删课 → 删章节 → 删进度」出现两条级联路径，
-- 徒增锁与死锁面，且 course_id 只是冗余查询列。

-- ---------------------------------------------------------------------------
-- 3.2 不回填逐章进度（有意为之，别当漏了）
-- 历史只有 study_record.progress 一个总数，没有「每章播到哪」的信息，
-- 按总数倒推逐章是编数据。兼容策略在代码侧：
--   · study_record 无逐章记录时，继续返回旧 progress（老学员不会突然掉到 0）
--   · 该学员第一次上报任意一章后，progress 一律改为「已完成章节数 / 总章节数」重算值
-- ---------------------------------------------------------------------------

-- ---------------------------------------------------------------------------
-- 3.3 历史 100% 记录补完成时间（口径：是否学完看「完成时间非空」）
-- ---------------------------------------------------------------------------
UPDATE `study_record`
SET `finish_time` = `last_time`
WHERE `progress` >= 100 AND `finish_time` IS NULL;

-- ===========================================================================
-- 四、enroll_count 全量重算（唯一允许写它的方式）
-- ===========================================================================

-- ---------------------------------------------------------------------------
-- 4.1 重算
-- 左连接聚合：没有学习权的课程计数必须落 0——种子里 842 / 1286 / 1534 这类
-- 手填数字在这一句之后全部变成真实值，这是 S-2 的核心验收点（A-S2-1）。
-- 天然幂等：连跑一百次结果相同。
-- ---------------------------------------------------------------------------
UPDATE `course` c
LEFT JOIN (
  SELECT `course_id`, COUNT(*) AS `cnt`
  FROM `user_course`
  WHERE `deleted` = 0
  GROUP BY `course_id`
) t ON t.`course_id` = c.`id`
SET c.`enroll_count` = COALESCE(t.`cnt`, 0);

-- ---------------------------------------------------------------------------
-- 4.2 清理「已购课程仍在购物车」的残留
-- B1 起加购/下单都会被拦，但历史购物车里可能还躺着已购课程
-- （实测 cart id=1 就是 student01 已支付的 course 2）。不清掉的话，
-- 用户结算时才会被拒，体验上是「点结算才报错」。
-- ---------------------------------------------------------------------------
DELETE FROM `cart`
WHERE EXISTS (
  SELECT 1 FROM `user_course` uc
  WHERE uc.`user_id` = `cart`.`user_id`
    AND uc.`course_id` = `cart`.`course_id`
    AND uc.`deleted` = 0
);
