package seb.vo;

import lombok.Data;

import java.util.List;

/**
 * 讲师编辑课程时使用的视图（V8）。
 *
 * <p>与公开的 {@link CourseDetailVO} 区别：这里返回章节的<b>完整内容</b>
 * （图文正文、附件地址、文件名/大小），因为讲师在编辑自己的课。
 * 公开详情接口对这些字段仍然清空。
 */
@Data
public class CourseEditVO {

    private CourseVO course;

    /** 章节完整信息（含正文 / 附件地址） */
    private List<ChapterVO> chapters;

    /** 是否已有待审核的修改；前端据此提示「再次提交会覆盖上一次申请」 */
    private Boolean pendingUpdate;
}
