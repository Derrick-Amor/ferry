-- ============================================================================
-- V7：课程章节支持多种内容类型（视频 / 图文 / 图片 / 附件）
-- ----------------------------------------------------------------------------
-- 背景：原来 course_chapter 只有 video_url，非视频章节只能显示一句「本节为图文章节」。
-- 现在章节可以承载：
--   1 视频（video_url）
--   2 图文（content，Markdown 正文）
--   3 图片（file_url，file_name）
--   4 附件（file_url，file_name，file_size）
-- 存量数据按「有视频地址 → 视频，否则 → 图文」回填，保持老课程的展示不变。
--
-- 同时把购物车数量归一到 1：课程一次购买永久使用，quantity 没有业务含义。
-- ============================================================================

SET NAMES utf8mb4;

ALTER TABLE `course_chapter`
  ADD COLUMN `content_type` tinyint NOT NULL DEFAULT '1'
      COMMENT '内容类型:1视频 2图文 3图片 4附件' AFTER `chapter_name`,
  ADD COLUMN `content` mediumtext
      COMMENT '图文正文(Markdown, 前端安全渲染)' AFTER `video_url`,
  ADD COLUMN `file_url` varchar(500) DEFAULT NULL
      COMMENT '图片/附件地址' AFTER `content`,
  ADD COLUMN `file_name` varchar(255) DEFAULT NULL
      COMMENT '附件原始文件名' AFTER `file_url`,
  ADD COLUMN `file_size` bigint DEFAULT NULL
      COMMENT '附件字节数' AFTER `file_name`,
  ADD CONSTRAINT `chk_chapter_content_type` CHECK (`content_type` IN (1, 2, 3, 4));

-- 存量回填：有视频地址的是视频章节，其余是历史「图文章节」
UPDATE `course_chapter`
SET `content_type` = CASE
    WHEN `video_url` IS NULL OR `video_url` = '' THEN 2
    ELSE 1
END;

-- 购物车：每门课只买一次，历史脏数据归一到 1
UPDATE `cart` SET `quantity` = 1 WHERE `quantity` <> 1;
