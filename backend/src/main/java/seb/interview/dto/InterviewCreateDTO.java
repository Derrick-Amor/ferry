package seb.interview.dto;

import lombok.Data;

/**
 * 创建面试会话的请求体。
 */
@Data
public class InterviewCreateDTO {

    /** 目标岗位，必填且必须在架 */
    private Long jobId;
    /** 简历原文，可选，≤8000 字（超限直接 400，不做静默截断） */
    private String resumeText;
}
