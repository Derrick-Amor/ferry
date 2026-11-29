package seb.interview.dto;

import lombok.Data;

/**
 * 提交回答的请求体。
 */
@Data
public class InterviewAnswerDTO {

    /** 轮次序号 */
    private Integer seq;
    /** 回答原文（≤3000 字，空或纯空白直接 400） */
    private String answer;
}
