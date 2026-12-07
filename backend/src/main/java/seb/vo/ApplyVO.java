package seb.vo;

import lombok.Data;
import seb.entity.Apply;

import java.time.LocalDateTime;

/**
 * 上/下架申请对外视图。
 *
 * <p>这张表最不该直接裸露：{@code auditorId}、{@code auditComment} 属于审核内部记录，
 * 学员侧的「我的申请」不需要看到审核人 ID。现在字段与实体一致是为了不改变既有响应，
 * 下一步要做的是按场景拆——学员看 {@code ApplyVO}，管理员看 {@code ApplyAuditVO}。
 */
@Data
public class ApplyVO {

    private Long id;

    /** 1.课程上架 2.职位上架 3.课程下架 4.职位下架 5.课程内容修改 */
    private Integer applyType;

    private Long targetId;

    private Long applicantId;

    private String reason;

    /** 0.待审核 1.通过 2.驳回 */
    private Integer status;

    private Long auditorId;

    private String auditComment;

    private LocalDateTime auditTime;

    private LocalDateTime createTime;

    /**
     * 实体转视图。
     *
     * @param apply 实体；为 null 时返回 null
     * @return 视图对象
     */
    public static ApplyVO of(Apply apply) {
        if (apply == null) {
            return null;
        }
        ApplyVO vo = new ApplyVO();
        vo.setId(apply.getId());
        vo.setApplyType(apply.getApplyType());
        vo.setTargetId(apply.getTargetId());
        vo.setApplicantId(apply.getApplicantId());
        vo.setReason(apply.getReason());
        vo.setStatus(apply.getStatus());
        vo.setAuditorId(apply.getAuditorId());
        vo.setAuditComment(apply.getAuditComment());
        vo.setAuditTime(apply.getAuditTime());
        vo.setCreateTime(apply.getCreateTime());
        return vo;
    }
}
