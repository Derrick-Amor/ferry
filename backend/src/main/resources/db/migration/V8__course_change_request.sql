-- ============================================================================
-- V8：教师修改课程内容，提交管理员审核
-- ----------------------------------------------------------------------------
-- 设计：修改不直接覆盖线上课程，而是先在 course.pending_payload 里放一份
-- CourseApplyDTO 的 JSON 快照，并生成一条 apply_type=5 的待审核申请。
-- 管理员通过后才把快照写回 course / course_chapter / course_tag；
-- 驳回时只清空 pending 标记，线上内容保持原样（已购学员不受影响）。
-- ============================================================================

ALTER TABLE `course`
  ADD COLUMN `pending_payload` mediumtext DEFAULT NULL
      COMMENT '待审核的课程修改快照(CourseApplyDTO JSON)' AFTER `deleted`,
  ADD COLUMN `pending_apply_id` bigint DEFAULT NULL
      COMMENT '待审核修改对应的 apply.id' AFTER `pending_payload`;

-- 申请类型扩展：5 = 课程内容修改
ALTER TABLE `apply` DROP CHECK `chk_apply_type`;
ALTER TABLE `apply` ADD CONSTRAINT `chk_apply_type` CHECK (`apply_type` IN (1, 2, 3, 4, 5));
