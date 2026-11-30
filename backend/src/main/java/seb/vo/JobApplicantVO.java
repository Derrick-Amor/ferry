package seb.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 候选人视图（企业端看投递者）。
 *
 * <p>字段取舍：{@code phone} / {@code email} 是<b>有意</b>暴露给招聘方的——企业要
 * 联系候选人。但登录名不给：它是账号凭证的一半，不该出现在招聘方的列表里。
 * 昵称为空时前端显示「未设置昵称」，而不是退回登录名。
 *
 * <p>简历两字段用字段级 NON_NULL：候选人没带简历时，原实现不放这两个键。
 */
@Data
public class JobApplicantVO {

    private Long applyId;

    private Long userId;

    private String nickname;

    private String phone;

    private String email;

    private Integer applyStatus;

    private LocalDateTime applyTime;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String resumeFileName;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String resumeFileUrl;
}
