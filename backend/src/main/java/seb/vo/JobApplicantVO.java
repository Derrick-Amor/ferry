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

    /**
     * 该职位是否已关闭（状态≠1 或职位已不存在）。
     *
     * <p>招聘方这一页有「改候选人状态」的下拉，职位下架后必须锁住入口（E-1）；
     * 前端不能靠「当前选中职位的 status」自己推——那份职位列表可能比这里的
     * 数据旧一个刷新周期，而这个字段与候选人数据同一次查询给出，不会错位。
     */
    private Boolean jobClosed;
}
