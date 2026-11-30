package seb.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 候选人视图（企业端看投递者）。
 *
 * <p>注意这里的取舍：{@code phone} / {@code email} 是<b>有意</b>暴露给招聘方的——
 * 企业要联系候选人。但 {@code username} 是登录名，其实没必要给；等前端确认没有人
 * 依赖它之后再删，现在先保持原样（这次只换类型，不动字段）。
 *
 * <p>简历两字段用字段级 NON_NULL：候选人没带简历时，原实现不放这两个键。
 */
@Data
public class JobApplicantVO {

    private Long applyId;

    private Long userId;

    private String nickname;

    private String username;

    private String phone;

    private String email;

    private Integer applyStatus;

    private LocalDateTime applyTime;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String resumeFileName;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String resumeFileUrl;
}
