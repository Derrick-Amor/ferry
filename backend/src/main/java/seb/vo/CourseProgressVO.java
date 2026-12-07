package seb.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 「我的学习进度」汇总（{@code GET /api/course/{id}/progress}，契约 N09）。
 *
 * <p>为什么单独一个 VO 而不是复用 {@link CourseStudyVO}：那个是「进学习页要加载什么」，
 * 这个是「我学到哪了」。前者带视频地址与章节名（重），后者只要 id + 两个数（轻），
 * 复盘页/仪表盘拉这个不会顺带把整份章节目录拖下来。
 */
@Data
public class CourseProgressVO {

    /** 课程进度（0~100，两位小数）；课程无章节时为 0 */
    private BigDecimal progress;

    private Integer completedChapterCount;

    private Integer totalChapterCount;

    /** 学完时间；未学完为 null（判定「是否学完」看这个字段非空，不看 progress==100） */
    private LocalDateTime finishTime;

    private List<ChapterProgressItem> chapters;

    /** 单章进度（不含视频地址与名称，只要「完成没 / 播到哪」） */
    @Data
    public static class ChapterProgressItem {

        private Long chapterId;

        private Boolean completed;

        private Integer maxPosition;

        /** 上报时的章节时长（秒）；没上报过为 0 */
        private Integer duration;
    }
}
