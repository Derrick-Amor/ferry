package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import seb.entity.AiInterviewTurn;
import seb.interview.model.GradeResult;
import seb.interview.model.RubricPoint;
import seb.interview.support.InterviewJson;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单题评分：逐点核验 + 证据子串校验 + 权重回填 + 失败分类。
 *
 * <p><b>为什么权重必须服务端回填。</b> 模型只回 {@code code}，{@code point} 与 {@code weight}
 * 一律用 rubric 里的原值覆盖。这样模型没有机会篡改权重（权重和恒为 1.00，A2 稳定），
 * 也把 {@code tech} 变成了「命中几个点」的函数——可复算、可审计。
 *
 * <p><b>证据校验不通过就降为 miss。</b> 这是 A4 的实现：模型很愿意编一句听起来像原文的话，
 * 一旦这种句子进了报告，学员就没法核对。所以只要 evidence 不是回答的子串
 * （或长度不在 5~30 字），该点直接判 miss 并清空 evidence。
 * 上限从 40 收到 30，是因为实测里更长的 evidence 多半是「拼了两句不相邻的话」。
 *
 * <p><b>失败要分类，不能只返回 null。</b> 超时与「模型不可用」在业务上处置不同：
 * 前者等报告阶段补评（12s 预算更宽），后者多半是 Key/网络问题，日志里必须分得开。
 * 因此 {@link #grade} 返回 {@link GradeAttempt}，把失败原因一起交出来。
 */
@Service
public class InterviewGradingService {

    private static final Logger log = LoggerFactory.getLogger(InterviewGradingService.class);

    /** 失败原因：超时（可延后补评） */
    public static final String REASON_TIMEOUT = "timeout";
    /** 失败原因：输出无法解析 / 结构不合格（可延后补评） */
    public static final String REASON_PARSE = "parse";
    /** 失败原因：模型不可用（Key / 网络 / 5xx） */
    public static final String REASON_UNAVAILABLE = "unavailable";

    /** 证据长度下限（字符） */
    private static final int EVIDENCE_MIN = 5;

    /** 证据长度上限（字符） */
    private static final int EVIDENCE_MAX = 30;

    /** 改进方向最多保留条数（新版提示词只要 1 条） */
    private static final int ADVICE_MAX = 1;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100L);

    private final InterviewPromptBuilder prompts;
    private final InterviewModelGateway gateway;
    private final InterviewJson json;

    public InterviewGradingService(InterviewPromptBuilder prompts,
                                   InterviewModelGateway gateway,
                                   InterviewJson json) {
        this.prompts = prompts;
        this.gateway = gateway;
        this.json = json;
    }

    /**
     * 评分一道题。
     *
     * @param turn      轮次（提供题干与 rubric）
     * @param answer    回答原文
     * @param jd        岗位描述（只用于 match 维度）
     * @param timeoutMs 本次调用超时：answer 阶段 6s、报告补评 12s
     * @return 评分结果或失败原因，二者必有其一
     */
    public GradeAttempt grade(AiInterviewTurn turn, String answer, String jd, long timeoutMs) {
        List<RubricPoint> points = RubricPoint.parse(json, turn.getRubric());
        if (points.isEmpty()) {
            log.warn("[interview] 评分为空 rubric，判定为不可评 seq={}", turn.getSeq());
            return GradeAttempt.fail(REASON_PARSE);
        }
        long start = System.currentTimeMillis();
        String system = prompts.gradingSystem();
        String user = prompts.gradingUser(turn, answer, jd);

        InterviewModelGateway.Reply reply = gateway.callGrade(system, user, timeoutMs);
        if (!reply.ok()) {
            log.warn("[interview] 评分调用失败 code={} seq={} elapsed={}ms",
                    reply.failureCode(), turn.getSeq(), System.currentTimeMillis() - start);
            return GradeAttempt.fail(toReason(reply.failureCode()));
        }

        GradeResult parsed = json.parse(reply.text(), GradeResult.class);
        if (parsed == null) {
            // 拿到输出但解析不过：评分温度本来就是 0，重试唯一的变化是这句追加提示
            String retryUser = user + "\n\n【补充说明】上次输出无法解析。这次只输出 JSON 对象，不要代码块。";
            InterviewModelGateway.Reply second = gateway.callGrade(system, retryUser, timeoutMs);
            if (!second.ok()) {
                log.warn("[interview] 评分重试失败 code={} seq={} elapsed={}ms",
                        second.failureCode(), turn.getSeq(), System.currentTimeMillis() - start);
                return GradeAttempt.fail(toReason(second.failureCode()));
            }
            parsed = json.parse(second.text(), GradeResult.class);
            if (parsed == null) {
                log.warn("[interview] 评分解析失败 code=PARSE_FAILED seq={} elapsed={}ms",
                        turn.getSeq(), System.currentTimeMillis() - start);
                return GradeAttempt.fail(REASON_PARSE);
            }
        }

        int got = parsed.getVerdicts() == null ? 0 : parsed.getVerdicts().size();
        if (got < points.size()) {
            // 模型只回了一部分：缺的点按 miss 计（verifyEvidence 兜底），但这条日志是提示词要再收紧的证据
            log.warn("[interview] 评分覆盖不全 seq={} got={} want={}", turn.getSeq(), got, points.size());
        }

        GradeResult verified = verifyEvidence(answer, parsed, points);
        log.info("[interview] 评分完成 seq={} tech={} verdicts={}/{} elapsed={}ms",
                turn.getSeq(), verified.getTech(), got, points.size(), System.currentTimeMillis() - start);
        return GradeAttempt.ok(verified);
    }

    /**
     * 证据校验 + 权重回填（A2 / A4）。
     *
     * <p>对 rubric 里的每个点：按 code 找模型判定；找不到按 miss。
     * 非 miss 的判定还要过一遍「evidence 是回答子串且长度 5~30」，不过就降级为 miss 并清空证据。
     *
     * @param answer 回答原文
     * @param raw    模型原始判定
     * @param points rubric
     * @return 校验后的结果（tech 已算出）
     */
    public GradeResult verifyEvidence(String answer, GradeResult raw, List<RubricPoint> points) {
        String safeAnswer = answer == null ? "" : answer;
        Map<String, GradeResult.Verdict> byCode = new HashMap<>();
        if (raw.getVerdicts() != null) {
            for (GradeResult.Verdict v : raw.getVerdicts()) {
                if (v != null && v.getCode() != null) {
                    byCode.put(v.getCode(), v);
                }
            }
        }

        GradeResult out = new GradeResult();
        List<GradeResult.Verdict> verdicts = new ArrayList<>(points.size());
        for (RubricPoint p : points) {
            GradeResult.Verdict v = byCode.get(p.getCode());
            if (v == null) {
                v = new GradeResult.Verdict();
                v.setCode(p.getCode());
                v.setVerdict(GradeResult.MISS);
            }
            v.setPoint(p.getPoint());
            v.setWeight(p.getWeight());
            if (!GradeResult.MISS.equals(v.getVerdict())) {
                String evidence = normalizeEvidence(safeAnswer, v.getEvidence());
                if (evidence == null) {
                    v.setVerdict(GradeResult.MISS);
                    v.setEvidence(null);
                } else {
                    v.setEvidence(evidence);
                }
            } else {
                v.setEvidence(null);
            }
            verdicts.add(v);
        }
        out.setVerdicts(verdicts);
        out.setStructure(clamp(raw.getStructure()));
        out.setMatch(clamp(raw.getMatch()));
        out.setTech(techOf(points, verdicts));
        out.setMissing(missingOf(verdicts));
        out.setAdvice(adviceOf(raw.getAdvice()));
        return out;
    }

    /**
     * 证据归一：必须是回答的子串，长度收敛到 5~30 字。
     *
     * <p>实测 GLM 很爱把一整句（甚至三个分句）当 evidence 抄回来，长度 40~60 字。
     * 如果按「超长就判 miss」处理，好答案会因为「引用太长」被打成 miss——
     * 这是把格式问题和事实问题混为一谈。所以这里做的是<b>截断</b>而不是否决：
     * <ol>
     *   <li>先确认整段是回答的子串（这一步才是防编造的关键，编的句子这里就出局了）；</li>
     *   <li>超过 30 字时，在 30 字内找最后一个句读（，。；、），从那里截断并去掉尾标点；</li>
     *   <li>找不到句读就硬截 30 字。</li>
     * </ol>
     * 截断后的片段仍然是原文的连续子串，所以 A4 的「不许改写、不许拼接」依然成立。
     *
     * @param answer   回答原文
     * @param raw      模型给的证据
     * @return 可用的证据；不是子串或过短时返回 null
     */
    private String normalizeEvidence(String answer, String raw) {
        if (raw == null) {
            return null;
        }
        String evidence = raw.trim();
        if (evidence.length() < EVIDENCE_MIN || !answer.contains(evidence)) {
            return null;
        }
        if (evidence.length() <= EVIDENCE_MAX) {
            return evidence;
        }
        int cut = -1;
        for (int i = EVIDENCE_MAX; i >= EVIDENCE_MIN; i--) {
            char c = evidence.charAt(i - 1);
            if (c == '，' || c == '。' || c == '；' || c == '、' || c == ',' || c == '.' || c == ';') {
                cut = i - 1;
                break;
            }
        }
        if (cut >= EVIDENCE_MIN) {
            return evidence.substring(0, cut);
        }
        return evidence.substring(0, EVIDENCE_MAX);
    }

    /**
     * 技术准确度 = Σ(权重 × 判定系数) × 100，保留 1 位小数。
     *
     * @param points   rubric
     * @param verdicts 判定
     * @return 0~100 的分数
     */
    public BigDecimal techOf(List<RubricPoint> points, List<GradeResult.Verdict> verdicts) {
        Map<String, String> verdictByCode = new LinkedHashMap<>();
        if (verdicts != null) {
            for (GradeResult.Verdict v : verdicts) {
                if (v != null && v.getCode() != null) {
                    verdictByCode.put(v.getCode(), v.getVerdict());
                }
            }
        }
        BigDecimal sum = BigDecimal.ZERO;
        if (points != null) {
            for (RubricPoint p : points) {
                BigDecimal weight = p.getWeight() == null ? BigDecimal.ZERO : p.getWeight();
                sum = sum.add(weight.multiply(GradeResult.coefficient(verdictByCode.get(p.getCode()))));
            }
        }
        return sum.multiply(HUNDRED).setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * 是否允许进入补评。
     *
     * <p>0 = answer 阶段超时/解析失败（延后），2 = 上次补评仍失败。
     * 两者都必须保留重试机会：若把 2 当终态，一次模型抖动就会让该题永远不计分，
     * 叠加「失败比例过高不生成报告」会形成学员白答一场的死锁（QA 缺陷 D1）。
     *
     * @param turn 轮次
     * @return true 表示需要（重新）评估
     */
    public boolean needsGrading(AiInterviewTurn turn) {
        return turn != null
                && (Integer.valueOf(0).equals(turn.getGradeStatus())
                    || Integer.valueOf(2).equals(turn.getGradeStatus()))
                && Integer.valueOf(1).equals(turn.getCounted())
                && Integer.valueOf(0).equals(turn.getVoided())
                && turn.getAnswer() != null
                && !turn.getAnswer().isBlank();
    }

    /**
     * 未命中的考察点原文（来自 rubric，不允许模型新增）。
     *
     * @param verdicts 判定
     * @return 未命中（含部分命中）的考察点
     */
    private List<String> missingOf(List<GradeResult.Verdict> verdicts) {
        List<String> missing = new ArrayList<>();
        for (GradeResult.Verdict v : verdicts) {
            if (!GradeResult.HIT.equals(v.getVerdict()) && v.getPoint() != null) {
                missing.add(v.getPoint());
            }
        }
        return missing;
    }

    /**
     * 改进方向：去空、最多 1 条（提示词只要一条，多了就是模型在凑字数）。
     *
     * @param raw 模型给的 advice
     * @return 清洗后的建议
     */
    private List<String> adviceOf(List<String> raw) {
        List<String> advice = new ArrayList<>();
        if (raw == null) {
            return advice;
        }
        for (String a : raw) {
            if (a == null || a.isBlank()) {
                continue;
            }
            advice.add(a.trim());
            if (advice.size() >= ADVICE_MAX) {
                break;
            }
        }
        return advice;
    }

    /**
     * 维度分夹取到 0~100 并保留 1 位；缺失（null）保持 null，
     * 报告会据此把该维标成「无数据」并判 partial。
     *
     * @param dim 模型给的整体维度
     * @return 夹取后的维度；输入 null 或分数 null 时返回 null
     */
    private GradeResult.Dim clamp(GradeResult.Dim dim) {
        if (dim == null || dim.getScore() == null) {
            return null;
        }
        BigDecimal score = dim.getScore();
        if (score.compareTo(BigDecimal.ZERO) < 0) {
            score = BigDecimal.ZERO;
        }
        if (score.compareTo(HUNDRED) > 0) {
            score = HUNDRED;
        }
        GradeResult.Dim clean = new GradeResult.Dim();
        clean.setScore(score.setScale(1, RoundingMode.HALF_UP));
        clean.setEvidence(dim.getEvidence());
        return clean;
    }

    /**
     * 网关失败代码 → 业务失败原因。
     *
     * @param failureCode 网关代码
     * @return timeout / unavailable
     */
    private String toReason(String failureCode) {
        return InterviewModelGateway.CODE_TIMEOUT.equals(failureCode) ? REASON_TIMEOUT : REASON_UNAVAILABLE;
    }

    /**
     * 一次评分尝试：成功带结果，失败带原因。
     *
     * @param result        评分结果，失败时为 null
     * @param failureReason timeout / parse / unavailable，成功时为 null
     */
    public record GradeAttempt(GradeResult result, String failureReason) {

        /**
         * 成功构造。
         *
         * @param result 结果
         * @return 尝试
         */
        public static GradeAttempt ok(GradeResult result) {
            return new GradeAttempt(result, null);
        }

        /**
         * 失败构造。
         *
         * @param reason 原因
         * @return 尝试
         */
        public static GradeAttempt fail(String reason) {
            return new GradeAttempt(null, reason);
        }

        /**
         * 是否失败。
         *
         * @return true 表示没拿到评分
         */
        public boolean failed() {
            return result == null;
        }
    }
}
