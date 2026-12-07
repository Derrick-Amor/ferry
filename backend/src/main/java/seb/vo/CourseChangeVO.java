package seb.vo;

import lombok.Data;
import seb.dto.CourseApplyDTO;

/**
 * 管理员查看「课程修改申请」时的视图（V8）。
 *
 * <p>同时给出线上课程与待审核的新内容，管理员不用自己对比两个接口。
 */
@Data
public class CourseChangeVO {

    private Long applyId;

    /** 0待审核 1已通过 2已驳回 */
    private Integer status;

    private String reason;

    private String auditComment;

    /** 当前线上课程 */
    private CourseVO current;

    /** 待审核的新内容；已处理或快照丢失时为 null */
    private CourseApplyDTO proposed;
}
