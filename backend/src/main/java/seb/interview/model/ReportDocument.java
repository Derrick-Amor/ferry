package seb.interview.model;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * v2 报告文档：{@code report_json} 与 SSE 的 {@code report} 事件同结构（PRD §6.2）。
 *
 * <p>刻意<b>不</b>加 {@code @JsonInclude(NON_NULL)}：{@code totals.score} 为 null
 * 是「样本不足」的合法表达，{@code scores} 为 null 是「反问轮不计分」的合法表达，
 * 前端要靠这些 null 决定显示什么。把它们吞掉，前端就只能靠猜。
 *
 * <p>{@code isFollowup} 用包装类型 {@code Boolean} 而不是 {@code boolean}：
 * Lombok 对 {@code boolean isXxx} 生成的是 {@code isXxx()}，Jackson 会把属性名压成 {@code followup}，
 * 与 PRD 的字段名对不上；用包装类型得到 {@code getIsFollowup()}，序列化出来才是 {@code isFollowup}。
 */
@Data
public class ReportDocument {

    /** 报告结构版本 */
    private int version = 2;
    private Long interviewId;
    private JobBrief job;
    private boolean hasResume;
    /** 生成时间，格式 yyyy-MM-dd HH:mm:ss */
    private String generatedAt;
    /** 评分模型名，便于溯源 */
    private String model;
    private Totals totals;
    /** 每一维的「最高/最低依据」，与 totals 同级（PRD §6.3 的硬要求） */
    private DimEvidence dimEvidence;
    private Weights weights;
    private Counts counts;
    /** null / insufficient / expired / partial */
    private String incomplete;
    /** 固定免责声明，与报告页文案逐字一致 */
    private String disclaimer;
    private List<Item> items = new ArrayList<>();

    /** 岗位简述 */
    @Data
    public static class JobBrief {
        private Long id;
        private String jobName;
        private String companyName;
        private String city;
    }

    /** 整场三维分与总分；样本不足时 score 为 null，某维缺失时该维为 null */
    @Data
    public static class Totals {
        private BigDecimal score;
        private BigDecimal tech;
        private BigDecimal structure;
        private BigDecimal match;
    }

    /** 固定权重口径：技术 50% / 表达 25% / 匹配 25% */
    @Data
    public static class Weights {
        private BigDecimal tech = new BigDecimal("0.5");
        private BigDecimal structure = new BigDecimal("0.25");
        private BigDecimal match = new BigDecimal("0.25");
    }

    /** 计数口径，QA 会逐项断言 */
    @Data
    public static class Counts {
        /** 固定 5 个主题位 */
        private int topics = 5;
        /** 已答轮次数（voided=0 且 answer 非空） */
        private int turns;
        /** 已评估且计入的轮次数 */
        private int graded;
        /** 评估失败的轮次数 */
        private int failed;
        /** 追问轮次数（parent_seq 非空且 voided=0） */
        private int followups;
    }

    /** 逐题卡片 */
    @Data
    public static class Item {
        private int seq;
        private String topic;
        private String topicLabel;
        private Boolean isFollowup;
        private boolean counted;
        private String question;
        /** 回答摘要（前 120 字），全文由前端再调详情接口拿 */
        private String answerSummary;
        private List<VerdictItem> verdicts = new ArrayList<>();
        private List<String> missing = new ArrayList<>();
        private List<String> advice = new ArrayList<>();
        /** 单题三维分；反问轮与评估失败的轮次为 null */
        private Scores scores;
        /** 反问轮：学员的问题 */
        private String myQuestion;
        /** 反问轮：AI 依据岗位描述的回答 */
        private String aiReply;
        /** 0 未评估 / 1 已评估 / 2 评估失败（附加字段，供前端区分「本题评估未完成」） */
        private Integer gradeStatus;
    }

    /** 单点判定（point/weight 由服务端回填） */
    @Data
    public static class VerdictItem {
        private String point;
        private BigDecimal weight;
        /** hit / partial / miss */
        private String verdict;
        private String evidence;
    }

    /** 单题三维分 */
    @Data
    public static class Scores {
        private BigDecimal tech;
        private BigDecimal structure;
        private BigDecimal match;
    }

    /**
     * 三维各自的「最高分依据 / 最低分依据」。
     *
     * <p>这个对象<b>永远存在</b>：某一维没有数据时，该维整体置 {@code null}，
     * 而不是把 {@code dimEvidence} 整个删掉——前端按固定的三段渲染，
     * 少一个 key 就要多写一次判空。
     */
    @Data
    public static class DimEvidence {
        private DimPair tech;
        private DimPair structure;
        private DimPair match;
    }

    /** 一维的 high/low 两条依据；只有一个有效样本时两者指向同一条 */
    @Data
    public static class DimPair {
        private EvidenceRef high;
        private EvidenceRef low;
    }

    /** 依据：来自哪一轮的哪句原话 */
    @Data
    public static class EvidenceRef {
        private int seq;
        private String evidence;
    }
}
