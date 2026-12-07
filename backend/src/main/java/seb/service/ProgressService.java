package seb.service;

import java.math.BigDecimal;

/**
 * 逐章学习进度服务：播放位置上报、手动完成、课程进度重算。
 *
 * <p><b>完成判定只有一个口径</b>（PRD §5.2）：
 * 有视频的章节看 {@code 历史最大播放位置 / 章节时长 >= 0.9}；无视频章节（图文/实验）
 * 由学员手动标记。两种路径最终都落成 {@code study_chapter_progress.completed = 1}，
 * 课程进度则一律「已完成章节数 / 有效章节总数」，不再由前端传一个百分比上来——
 * 前端传百分比时，「拖到片尾再拖回开头」会被算成 100%，那是假的。
 */
public interface ProgressService {

    /**
     * 上报一次播放位置。
     *
     * <p>位置单调不减（{@code GREATEST}）；到 90% 自动完成；随后重算课程进度并落库。
     *
     * @param userId      用户ID
     * @param courseId    课程ID
     * @param chapterId   章节ID
     * @param positionSec 本次上报的播放位置（秒）
     * @param durationSec 本次上报的章节总时长（秒）
     * @return 重算后的课程进度（0~100，两位小数）
     */
    BigDecimal reportChapterPosition(Long userId, Long courseId, Long chapterId,
                                     Integer positionSec, Integer durationSec);

    /**
     * 手动标记某章完成（仅限无视频章节）。
     *
     * @param userId    用户ID
     * @param courseId  课程ID
     * @param chapterId 章节ID
     * @return 重算后的课程进度（0~100，两位小数）
     */
    BigDecimal markChapterCompleted(Long userId, Long courseId, Long chapterId);

    /**
     * 重算并落库某人在某课程的进度。
     *
     * @param userId   用户ID
     * @param courseId 课程ID
     * @return 重算后的课程进度（0~100，两位小数）
     */
    BigDecimal recomputeCourseProgress(Long userId, Long courseId);

    /**
     * 某章是否已完成（回答「当前状态」，不是「本次是否触发过标记」）。
     *
     * @param userId    用户ID
     * @param courseId  课程ID
     * @param chapterId 章节ID
     * @return 已完成为 true
     */
    boolean isChapterCompleted(Long userId, Long courseId, Long chapterId);

    /**
     * 讲师增删章节后，重算该课程所有学员的进度（A-S4-7）。
     *
     * <p>分母变了（章节总数变化），已完成章节数没变，所以每个人的百分比都要重算——
     * 否则讲师加一章，所有学员的进度会凭空「变高」或「变低」却没人发现。
     *
     * @param courseId 课程ID
     */
    void onChaptersChanged(Long courseId);
}
