package seb.interview.vo;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 会话详情 / 断线续答（{@code GET /api/interview/{id}}）。
 *
 * <p><b>这是字段白名单，不是实体的镜像。</b> 三个字段永远不出现：
 * {@code resumeText}（8000 字没必要每次进页面都回传）、分数（面试中不给分）、
 * 考察点与逐点判定（A6：{@code status=1} 时响应体任何层级都不许出现这些 key）。
 * 用显式字段类而不是 {@code Map}，就是从结构上杜绝「顺手 put 进去」。
 *
 * <p>{@code turns} 按 seq 升序，<b>包含</b> {@code voided=1} 的行（带 {@code voided:true}）：
 * 换题是审计信息，前端自己过滤即可，后端藏起来反而解释不清「第 3 题去哪了」。
 */
@Getter
@Builder
public class InterviewDetailVO {

    private Long id;
    private Long jobId;
    private String jobName;
    private String companyName;
    /** 0 待开始 / 1 进行中 / 2 已完成 */
    private Integer status;
    private boolean hasResume;
    private int resumeChars;
    /** voided=0 的轮次数 */
    private int turnCount;
    /** 当前待答轮次；没有则为 null */
    private PendingVO pending;
    @Builder.Default
    private List<TurnVO> turns = new ArrayList<>();
    /** 还能换几次题 */
    private int swapRemaining;
    /** status=2 且有 v2 报告 */
    private boolean reportReady;
    /** status=2 但没有 v2 报告（旧版记录） */
    private boolean legacy;

    /** 当前待答的一题 */
    @Getter
    @Builder
    public static class PendingVO {
        private Integer seq;
        private String topic;
        private String topicLabel;
        private String question;
        /** 是否追问 */
        private Boolean isFollowup;
    }

    /** 一轮问答（不含任何评分信息） */
    @Getter
    @Builder
    public static class TurnVO {
        private Integer seq;
        private String topic;
        private String topicLabel;
        private Boolean isFollowup;
        private String question;
        private String answer;
        private Integer answerChars;
        private boolean voided;
        private LocalDateTime askedAt;
        /** 仅反问轮非空 */
        private String aiReply;
    }
}
