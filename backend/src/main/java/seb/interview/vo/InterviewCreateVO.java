package seb.interview.vo;

import lombok.Builder;
import lombok.Getter;

/**
 * 创建会话的响应：前端只拿 interviewId 去跳转，其余字段用于会话页首屏头部。
 */
@Getter
@Builder
public class InterviewCreateVO {

    private Long interviewId;
    /** 恒为 0（待开始） */
    private Integer status;
    private String jobName;
    private String companyName;
    private String city;
}
