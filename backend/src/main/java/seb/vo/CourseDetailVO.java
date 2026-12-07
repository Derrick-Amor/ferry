package seb.vo;

import lombok.Data;

import java.util.List;

/**
 * 课程详情：课程本体 + 章节目录 + 当前用户是否已购。
 *
 * <p>三个字段原来塞在一个 HashMap 里，前端拿到的是 `Object`，字段名写错要到
 * 运行时才发现。定成 VO 之后，「course 是 CourseVO、chapters 是数组」由类型保证。
 */
@Data
public class CourseDetailVO {

    private CourseVO course;

    private List<ChapterVO> chapters;

    /** 当前用户能否学习（免费课或已购买），未登录时为 false */
    private Boolean purchased;

    /** 当前用户是否已收藏；未登录时为 false */
    private Boolean collected;
}
