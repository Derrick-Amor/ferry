package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import seb.entity.AiInterview;
import seb.entity.AiInterviewTurn;
import seb.entity.Job;
import seb.interview.config.InterviewProperties;
import seb.interview.model.GradeResult;
import seb.interview.model.InterviewTopic;
import seb.interview.model.ReportDocument;
import seb.interview.model.RubricPoint;
import seb.interview.support.InterviewJson;
import seb.interview.vo.InterviewReportVO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 报告聚合与落库。算法**逐条对应架构 §6.11**（QA 只拿原始行复算，不再调接口）。
 *
 * <p><b>计入集合</b>：{@code counted=1 AND voided=0 AND answer != null AND grade_status=1}。
 *
 * <p><b>三维各自算分母</b>：某一轮缺 {@code structure} 只是不进 structure 的分母，
 * 绝不等于 0 分。所以三个维度是三套独立的 Σw 与 Σw·d。
 *
 * <p><b>tech 现算</b>：由 {@code rubric} + {@code grade_json.verdicts} 重算，
 * 忽略 {@code grade_json.tech}——写库时的 tech 是同一算法的产物，
 * 但重算才能让 QA 只读原始行就复算出同样的数。
 *
 * <p><b>舍入顺序定死</b>：先 {@code round1} 三个维度，再用已舍入的三维算总分再 {@code round1}。
 * 反过来（先算总分再舍入）会在缓存命中与首次生成之间差 0.1，A14 的「两次总分逐位相同」会红。
 *
 * <p><b>降级顺序</b>：先 {@code insufficient}（样本量不够，三维全 null），再 {@code partial}
 * （缺维 → 该维 null → 总分 null）。缺维按 0 分算是明确禁止的：那是把模型抖动变成扣分。
 */
@Service
public class InterviewReportService {

    private static final Logger log = LoggerFactory.getLogger(InterviewReportService.class);

    /** 固定免责声明（P0-13 / A17 逐字断言，改一个字就红） */
    public static final String DISCLAIMER =
            "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。";

    /** 回答摘要长度 */
    private static final int SUMMARY_CHARS = 120;

    /** 计入总分的主题位下限（Q2：少于 3 个不出总分） */
    private static final int MIN_TOPICS_FOR_SCORE = 3;

    private static final BigDecimal W_TECH = new BigDecimal("0.5");
    private static final BigDecimal W_STRUCTURE = new BigDecimal("0.25");
    private static final BigDecimal W_MATCH = new BigDecimal("0.25");
    /** 追问权重 */
    private static final BigDecimal FOLLOWUP_WEIGHT = new BigDecimal("0.5");
    /** 主问题权重 */
    private static final BigDecimal QUESTION_WEIGHT = BigDecimal.ONE;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final InterviewStateService state;
    private final InterviewJson json;
    private final InterviewProperties props;
    private final InterviewGradingService grading;

    public InterviewReportService(InterviewStateService state,
                                  InterviewJson json,
                                  InterviewProperties props,
                                  InterviewGradingService grading) {
        this.state = state;
        this.json = json;
        this.props = props;
        this.grading = grading;
    }

    /**
     * 聚合报告（纯计算，不写库）。
     *
     * @param interview 面试
     * @param job       岗位，可为 null（岗位被删的情况）
     * @param turns     全部轮次（可含作废）
     * @return 报告文档
     */
    public ReportDocument aggregate(AiInterview interview, Job job, List<AiInterviewTurn> turns) {
        List<AiInterviewTurn> active = new ArrayList<>();
        if (turns != null) {
            for (AiInterviewTurn t : turns) {
                if (t != null && Integer.valueOf(0).equals(t.getVoided())) {
                    active.add(t);
                }
            }
        }

        ReportDocument doc = new ReportDocument();
        doc.setInterviewId(interview.getId());
        doc.setJob(jobBrief(interview, job));
        doc.setHasResume(interview.getResumeText() != null && !interview.getResumeText().isBlank());
        doc.setGeneratedAt(LocalDateTime.now().format(TIME_FMT));
        doc.setModel(props.getGradeModel());
        doc.setDisclaimer(DISCLAIMER);
        doc.setWeights(new ReportDocument.Weights());

        // ---- 计数与卡片（口径见 §6.11.3）：turns 只数「问过且答过」的轮次 ----
        ReportDocument.Counts counts = new ReportDocument.Counts();
        List<ReportDocument.Item> items = new ArrayList<>();
        List<AiInterviewTurn> included = new ArrayList<>();
        Set<String> scoreableTopics = new HashSet<>();
        int followups = 0;
        int graded = 0;
        int failed = 0;
        for (AiInterviewTurn t : active) {
            boolean answered = t.getAnswer() != null && !t.getAnswer().isBlank();
            if (answered) {
                items.add(itemOf(t));
            }
            if (t.getParentSeq() != null) {
                followups++;
            }
            if (!Integer.valueOf(1).equals(t.getCounted()) || !answered) {
                continue;
            }
            if (!InterviewTopic.ASK_BACK.getCode().equals(t.getTopic())) {
                scoreableTopics.add(t.getTopic());
            }
            if (Integer.valueOf(1).equals(t.getGradeStatus())) {
                graded++;
                included.add(t);
            } else if (Integer.valueOf(2).equals(t.getGradeStatus())) {
                failed++;
            }
        }
        // 与 §6.4 turnCount、items 长度同口径：voided=0 且 answer 非空；未答的 pending 不计数
        counts.setTurns(items.size());
        counts.setFollowups(followups);
        counts.setGraded(graded);
        counts.setFailed(failed);
        doc.setCounts(counts);
        doc.setItems(items);

        ReportDocument.Totals totals = new ReportDocument.Totals();
        ReportDocument.DimEvidence dimEvidence = new ReportDocument.DimEvidence();
        doc.setTotals(totals);
        doc.setDimEvidence(dimEvidence);

        // ---- ① 先判 insufficient：样本量不够就什么都不算 ----
        if (scoreableTopics.size() < MIN_TOPICS_FOR_SCORE || included.isEmpty()) {
            doc.setIncomplete("insufficient");
            return doc;
        }

        // ---- ② 三维各自加权（分母互不影响）----
        List<Row> rows = buildRows(included);
        BigDecimal tech = weightedOf(rows, Dim.TECH);
        BigDecimal structure = weightedOf(rows, Dim.STRUCTURE);
        BigDecimal match = weightedOf(rows, Dim.MATCH);
        totals.setTech(tech);
        totals.setStructure(structure);
        totals.setMatch(match);
        dimEvidence.setTech(pairOf(rows, Dim.TECH));
        dimEvidence.setStructure(pairOf(rows, Dim.STRUCTURE));
        dimEvidence.setMatch(pairOf(rows, Dim.MATCH));

        // ---- ③ 缺维 → partial；三维齐全才算总分 ----
        if (tech == null || structure == null || match == null) {
            doc.setIncomplete("partial");
            return doc;
        }
        totals.setScore(W_TECH.multiply(tech)
                .add(W_STRUCTURE.multiply(structure))
                .add(W_MATCH.multiply(match))
                .setScale(1, RoundingMode.HALF_UP));
        doc.setIncomplete(null);
        return doc;
    }

    /**
     * 聚合 + 落库（1→2 CAS）。若并发请求已经先完成了，就把已落库的报告读回来，
     * 保证两次调用总分逐位相同（A14）。
     *
     * @param interview 面试
     * @param job       岗位
     * @param turns     轮次
     * @return 最终报告（可能是本次生成的，也可能是别人的）
     */
    public ReportDocument buildAndSave(AiInterview interview, Job job, List<AiInterviewTurn> turns) {
        ReportDocument doc = aggregate(interview, job, turns);
        // 有轮次补评后仍失败：分数只基于已评题目，如实标注，不伪装成完整报告。
        // 优先级：insufficient / partial 已在 aggregate 内定好，不覆盖。
        if (doc.getIncomplete() == null && doc.getCounts() != null
                && doc.getCounts().getFailed() > 0) {
            doc.setIncomplete("grade_incomplete");
        }
        String reportJson = json.write(doc);
        boolean ok = state.finish(interview.getId(), reportJson,
                doc.getTotals().getScore(), doc.getTotals().getTech(),
                doc.getTotals().getStructure(), doc.getTotals().getMatch());
        if (ok) {
            log.info("[interview] 报告已生成 id={} score={} tech={} structure={} match={} graded={} failed={} incomplete={}",
                    interview.getId(), doc.getTotals().getScore(), doc.getTotals().getTech(),
                    doc.getTotals().getStructure(), doc.getTotals().getMatch(),
                    doc.getCounts().getGraded(), doc.getCounts().getFailed(), doc.getIncomplete());
            return doc;
        }
        ReportDocument cached = readReport(interview.getId());
        return cached == null ? doc : cached;
    }

    /**
     * 读取已落库的报告（并发保护用）。
     *
     * @param interviewId 面试ID
     * @return 报告；不存在或解析失败为 null
     */
    public ReportDocument readReport(Long interviewId) {
        AiInterview latest = state.loadById(interviewId);
        if (latest == null || latest.getReportJson() == null) {
            return null;
        }
        return json.parse(latest.getReportJson(), ReportDocument.class);
    }

    /**
     * 旧记录的报告视图：原样吐 {@code result}，不解析、不拆分。
     *
     * @param interview 面试
     * @return 双形态 VO 的 legacy 分支
     */
    public InterviewReportVO legacyOf(AiInterview interview) {
        return InterviewReportVO.builder()
                .legacy(true)
                .score(interview.getScore())
                .rawResult(interview.getResult())
                .createTime(interview.getCreateTime())
                .build();
    }

    /**
     * 新报告视图：把 {@code report_json} 解析成树原样下发（不再过一遍 POJO）。
     *
     * @param interview 面试
     * @return 双形态 VO 的 report 分支
     */
    public InterviewReportVO reportOf(AiInterview interview) {
        Object report = interview.getReportJson() == null ? null : json.readTree(interview.getReportJson());
        if (report == null) {
            // JSON 坏了也要能看：退化成原始文本，总比 500 好
            report = interview.getReportJson();
        }
        return InterviewReportVO.builder().legacy(false).report(report).build();
    }

    // ------------------------------------------------------------------
    // 逐轮取值与证据
    // ------------------------------------------------------------------

    /** 三个维度，只用于在本类内部选择取值与证据 */
    private enum Dim {
        TECH, STRUCTURE, MATCH
    }

    /**
     * 一轮在报告里的全部取值。
     *
     * <p>{@code tech} 由 rubric + verdicts 现算（忽略 grade_json.tech）；
     * 缺 rubric 或缺 verdicts 时该轮不进 tech 的分母。
     */
    private static final class Row {
        private AiInterviewTurn turn;
        private BigDecimal weight;
        private BigDecimal tech;
        private BigDecimal structure;
        private BigDecimal match;
        private String techEvidence;
        private String structureEvidence;
        private String matchEvidence;
    }

    private List<Row> buildRows(List<AiInterviewTurn> included) {
        List<Row> rows = new ArrayList<>(included.size());
        for (AiInterviewTurn t : included) {
            Row row = new Row();
            row.turn = t;
            row.weight = t.getParentSeq() == null ? QUESTION_WEIGHT : FOLLOWUP_WEIGHT;
            GradeResult grade = t.getGradeJson() == null
                    ? null : json.parse(t.getGradeJson(), GradeResult.class);
            if (grade != null) {
                List<RubricPoint> rubric = RubricPoint.parse(json, t.getRubric());
                if (!rubric.isEmpty() && grade.getVerdicts() != null && !grade.getVerdicts().isEmpty()) {
                    row.tech = grading.techOf(rubric, grade.getVerdicts());
                    row.techEvidence = firstNonMissEvidence(grade.getVerdicts());
                }
                if (grade.getStructure() != null && grade.getStructure().getScore() != null) {
                    row.structure = grade.getStructure().getScore();
                    row.structureEvidence = grade.getStructure().getEvidence();
                }
                if (grade.getMatch() != null && grade.getMatch().getScore() != null) {
                    row.match = grade.getMatch().getScore();
                    row.matchEvidence = grade.getMatch().getEvidence();
                }
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * 某一维的加权平均：只在「该维有值」的轮次上算分母。
     *
     * @param rows 计入轮次
     * @param dim  维度
     * @return round1 后的分数；该维无有效轮次时 null
     */
    private BigDecimal weightedOf(List<Row> rows, Dim dim) {
        BigDecimal numerator = BigDecimal.ZERO;
        BigDecimal denominator = BigDecimal.ZERO;
        for (Row row : rows) {
            BigDecimal value = valueOf(row, dim);
            if (value == null) {
                continue;
            }
            numerator = numerator.add(row.weight.multiply(value));
            denominator = denominator.add(row.weight);
        }
        if (denominator.signum() <= 0) {
            return null;
        }
        return numerator.divide(denominator, 1, RoundingMode.HALF_UP);
    }

    /**
     * 某一维的 high/low 依据。并列时取 seq 更小者（结果可复现）。
     *
     * @param rows 计入轮次
     * @param dim  维度
     * @return high/low；该维无可用依据时 null
     */
    private ReportDocument.DimPair pairOf(List<Row> rows, Dim dim) {
        Row high = null;
        Row low = null;
        BigDecimal highValue = null;
        BigDecimal lowValue = null;
        for (Row row : rows) {
            BigDecimal value = valueOf(row, dim);
            if (value == null) {
                continue;
            }
            String evidence = evidenceOf(row, dim);
            if (dim == Dim.TECH && (evidence == null || evidence.isBlank())) {
                // tech 的依据只能来自「非 miss 且带原文」的判定；没有就不拿这一轮当依据
                continue;
            }
            if (highValue == null || value.compareTo(highValue) > 0
                    || (value.compareTo(highValue) == 0 && seqOf(row) < seqOf(high))) {
                high = row;
                highValue = value;
            }
            if (lowValue == null || value.compareTo(lowValue) < 0
                    || (value.compareTo(lowValue) == 0 && seqOf(row) < seqOf(low))) {
                low = row;
                lowValue = value;
            }
        }
        if (high == null) {
            return null;
        }
        ReportDocument.DimPair pair = new ReportDocument.DimPair();
        pair.setHigh(evidenceRef(high, dim));
        pair.setLow(evidenceRef(low, dim));
        return pair;
    }

    private ReportDocument.EvidenceRef evidenceRef(Row row, Dim dim) {
        ReportDocument.EvidenceRef ref = new ReportDocument.EvidenceRef();
        ref.setSeq(seqOf(row));
        ref.setEvidence(evidenceOf(row, dim));
        return ref;
    }

    private BigDecimal valueOf(Row row, Dim dim) {
        switch (dim) {
            case TECH:
                return row.tech;
            case STRUCTURE:
                return row.structure;
            default:
                return row.match;
        }
    }

    private String evidenceOf(Row row, Dim dim) {
        switch (dim) {
            case TECH:
                return row.techEvidence;
            case STRUCTURE:
                return row.structureEvidence;
            default:
                return row.matchEvidence;
        }
    }

    private int seqOf(Row row) {
        return row == null || row.turn.getSeq() == null ? 0 : row.turn.getSeq();
    }

    /**
     * tech 依据：该轮 verdicts 里第一条「非 miss 且 evidence 非空」的原文。
     *
     * @param verdicts 逐点判定（已过子串校验，miss 的 evidence 必为 null）
     * @return 证据或 null
     */
    private String firstNonMissEvidence(List<GradeResult.Verdict> verdicts) {
        for (GradeResult.Verdict v : verdicts) {
            if (v == null || GradeResult.MISS.equals(v.getVerdict())) {
                continue;
            }
            if (v.getEvidence() != null && !v.getEvidence().isBlank()) {
                return v.getEvidence();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 卡片
    // ------------------------------------------------------------------

    /**
     * 单轮 → 报告卡片。反问轮的形状与计分轮不同（PRD §6.2 有专门说明）。
     *
     * @param t 轮次（调用方保证 answer 非空）
     * @return 卡片
     */
    private ReportDocument.Item itemOf(AiInterviewTurn t) {
        boolean askBack = InterviewTopic.ASK_BACK.getCode().equals(t.getTopic());
        ReportDocument.Item item = new ReportDocument.Item();
        item.setSeq(t.getSeq() == null ? 0 : t.getSeq());
        item.setTopic(t.getTopic());
        item.setTopicLabel(InterviewTopic.labelOf(t.getTopic()));
        item.setIsFollowup(t.getParentSeq() != null);
        item.setCounted(!askBack && Integer.valueOf(1).equals(t.getCounted()));
        item.setQuestion(t.getQuestion());
        item.setGradeStatus(t.getGradeStatus());
        item.setAnswerSummary(summaryOf(t.getAnswer()));

        if (askBack) {
            item.setCounted(false);
            item.setMyQuestion(t.getAnswer());
            item.setAiReply(t.getAiReply());
            item.setVerdicts(new ArrayList<>());
            item.setMissing(new ArrayList<>());
            item.setScores(null);
            return item;
        }

        GradeResult grade = t.getGradeJson() == null ? null : json.parse(t.getGradeJson(), GradeResult.class);
        if (grade == null) {
            item.setVerdicts(new ArrayList<>());
            item.setMissing(new ArrayList<>());
            item.setAdvice(new ArrayList<>());
            item.setScores(null);
            return item;
        }
        List<ReportDocument.VerdictItem> verdicts = new ArrayList<>();
        if (grade.getVerdicts() != null) {
            for (GradeResult.Verdict v : grade.getVerdicts()) {
                ReportDocument.VerdictItem vi = new ReportDocument.VerdictItem();
                vi.setPoint(v.getPoint());
                vi.setWeight(v.getWeight());
                vi.setVerdict(v.getVerdict());
                vi.setEvidence(v.getEvidence());
                verdicts.add(vi);
            }
        }
        item.setVerdicts(verdicts);
        item.setMissing(grade.getMissing() == null ? new ArrayList<>() : grade.getMissing());
        item.setAdvice(grade.getAdvice() == null ? new ArrayList<>() : grade.getAdvice());
        ReportDocument.Scores scores = new ReportDocument.Scores();
        scores.setTech(techOf(t, grade));
        scores.setStructure(grade.getStructure() == null ? null : grade.getStructure().getScore());
        scores.setMatch(grade.getMatch() == null ? null : grade.getMatch().getScore());
        item.setScores(scores);
        return item;
    }

    /**
     * 单题技术分：与整体口径同源（rubric + verdicts 现算），保证「卡片之和不矛盾」。
     *
     * @param turn  轮次
     * @param grade 评分
     * @return tech 或 null（缺 rubric / 缺 verdicts）
     */
    private BigDecimal techOf(AiInterviewTurn turn, GradeResult grade) {
        List<RubricPoint> rubric = RubricPoint.parse(json, turn.getRubric());
        if (rubric.isEmpty() || grade.getVerdicts() == null || grade.getVerdicts().isEmpty()) {
            return grade.getTech();
        }
        return grading.techOf(rubric, grade.getVerdicts());
    }

    /**
     * 回答摘要：压平空白、截 120 字。全文由前端再调详情接口按 seq 合并（R3）。
     *
     * @param answer 回答原文
     * @return 摘要
     */
    private String summaryOf(String answer) {
        if (answer == null) {
            return null;
        }
        String text = answer.replaceAll("\\s+", " ").trim();
        return text.length() <= SUMMARY_CHARS ? text : text.substring(0, SUMMARY_CHARS) + "…";
    }

    private ReportDocument.JobBrief jobBrief(AiInterview interview, Job job) {
        ReportDocument.JobBrief brief = new ReportDocument.JobBrief();
        if (job != null) {
            brief.setId(job.getId());
            brief.setJobName(job.getJobName());
            brief.setCompanyName(job.getCompanyName());
            brief.setCity(job.getCity());
        } else {
            brief.setId(interview.getJobId());
        }
        return brief;
    }
}
