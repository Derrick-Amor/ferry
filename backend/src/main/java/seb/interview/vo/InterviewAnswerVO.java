package seb.interview.vo;

import lombok.Builder;
import lombok.Getter;

/**
 * 提交回答的响应（{@code POST /api/interview/{id}/answer}）。
 *
 * <p>刻意<b>只</b>回「下一步做什么」，不回本題得了多少分：面试中给分会让学员边答边看分、
 * 反复重答，破坏「一次一题」的节奏（PRD §3.3）。
 */
@Getter
@Builder
public class InterviewAnswerVO {

    private Integer seq;
    /** 去空白后的字数 */
    private Integer answerChars;
    /** followup / next / finish */
    private String nextAction;
    /** 仅追问非空：too_short / all_miss */
    private String followupReason;
    /** 已作答的计分主题位数（不含 ask_back） */
    private int answeredTopics;
    /** 固定 5 */
    private int totalTopics;
    /** 仅反问轮非空 */
    private String aiReply;
}
