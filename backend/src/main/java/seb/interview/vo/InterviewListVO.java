package seb.interview.vo;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 「我的面试」列表（{@code GET /api/interview/my}）。
 *
 * <p>列表项字段名用 {@code totalScore} 而不是 {@code score}：旧版计分是「填了几道题」，
 * 与新版三维加权总分不是一回事，同一个字段名会让人以为是同一口径。
 * {@code bestScore} 也只统计新版报告（旧口径不参与），否则「最高分」会被一条 100 分的空记录顶掉。
 */
@Getter
@Builder
public class InterviewListVO {

    private long total;
    /** 新版报告的最高分；无记录为 null */
    private BigDecimal bestScore;
    /** 产生 bestScore 的那场岗位名，与 bestScore 同源（同为 null 或指向同一条记录） */
    private String bestJobName;
    /** 最近一次（不限状态） */
    private LatestVO latest;
    @Builder.Default
    private List<Item> items = new ArrayList<>();

    /** 页头「最近一次」：进行中的会话没有 finishTime，所以还要给 status 与 createTime */
    @Getter
    @Builder
    public static class LatestVO {
        private Long id;
        private String jobName;
        /** 0 待开始 / 1 进行中 / 2 已完成，决定按钮是「继续练习」还是「查看报告」 */
        private Integer status;
        private String createTime;
        private LocalDateTime finishTime;
    }

    /** 列表一行 */
    @Getter
    @Builder
    public static class Item {
        private Long id;
        private Long jobId;
        private String jobName;
        private String companyName;
        /** 0 待开始 / 1 进行中 / 2 已完成 */
        private Integer status;
        /** 新版总分；legacy 与进行中为 null */
        private BigDecimal totalScore;
        private BigDecimal techScore;
        private BigDecimal structureScore;
        private BigDecimal matchScore;
        /** voided=0 的轮次数 */
        private int turnCount;
        private LocalDateTime createTime;
        private LocalDateTime finishTime;
        /** 旧版记录：已完成但没有 v2 报告 */
        private boolean legacy;
    }
}
