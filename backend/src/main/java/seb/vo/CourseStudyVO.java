package seb.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 学习页数据：课程 + 章节目录 + 学习进度。
 *
 * <p>与 {@link CourseDetailVO} 的区别是多了 progress/chapterId、少了 purchased：
 * 学习页的前提就是「已购买且已上架」，再返回一个恒为 true 的字段没有意义。
 */
@Data
public class CourseStudyVO {

    private CourseVO course;

    private List<ChapterVO> chapters;

    /** 0~100 的完成度；没有学习记录时为 0 */
    private BigDecimal progress;

    /** 上次学到第几章；没有记录时为 null */
    private Long chapterId;
}
