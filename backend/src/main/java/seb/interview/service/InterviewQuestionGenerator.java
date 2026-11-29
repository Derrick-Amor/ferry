package seb.interview.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import seb.entity.AiInterviewTurn;
import seb.interview.config.InterviewProperties;
import seb.interview.model.GradeResult;
import seb.interview.model.InterviewTopic;
import seb.interview.model.NextAction;
import seb.interview.model.QuestionContext;
import seb.interview.model.QuestionDraft;
import seb.interview.model.RubricPoint;
import seb.interview.support.InterviewJson;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 出题主流程：调用 → 解析 → 校验 → 重试一次 → 降级到备用题库。
 *
 * <p>两条失败路径刻意区分开：
 * <ul>
 *   <li><b>模型不可用 / 超时</b>（{@code MODEL_UNAVAILABLE} / {@code MODEL_TIMEOUT}）：
 *       直接降级。再试一次只会把 30s 变成 60s，而用户已经等了半分钟，
 *       重试的收益远小于「立刻给一道题」。</li>
 *   <li><b>能拿到输出但解析/校验不过</b>（{@code PARSE_FAILED}）：用温度 0 重试一次，
 *       并追加「上次输出无法解析」的提示。这是模型跑偏，重试真的有用。</li>
 * </ul>
 *
 * <p>{@link #decideFollowup} 是追问门槛的唯一实现（A5）：字数门槛与「权重最高的两个点全 miss」
 * 是并列条件，配额是两条同时生效的上限。判定集中在这里，编排层不再写第二套规则。
 */
@Service
public class InterviewQuestionGenerator {

    private static final Logger log = LoggerFactory.getLogger(InterviewQuestionGenerator.class);

    /** 失败代码：解析 / 校验不过（已重试） */
    public static final String CODE_PARSE_FAILED = "PARSE_FAILED";

    /** 出题种类 */
    public enum Kind {
        /** 主问题 */
        MAIN,
        /** 追问 */
        FOLLOWUP
    }

    /** rubric 里的 code 长度上限（提示词约束，落库前再挡一次） */
    private static final int MAX_CODE_LENGTH = 24;

    /** 题干最短长度：太短的题干多半是模型把「问题」写成了「话题」 */
    private static final int MIN_QUESTION_LENGTH = 10;

    private final InterviewPromptBuilder prompts;
    private final InterviewModelGateway gateway;
    private final InterviewFallbackBank bank;
    private final InterviewJson json;
    private final InterviewProperties props;

    public InterviewQuestionGenerator(InterviewPromptBuilder prompts,
                                      InterviewModelGateway gateway,
                                      InterviewFallbackBank bank,
                                      InterviewJson json,
                                      InterviewProperties props) {
        this.prompts = prompts;
        this.gateway = gateway;
        this.bank = bank;
        this.json = json;
        this.props = props;
    }

    /**
     * 出一道题（主问题或追问）。
     *
     * @param ctx  出题上下文
     * @param kind 主问题 / 追问
     * @return 题目草稿，永不返回 null（最差也是备用题库的题）
     */
    public QuestionDraft generate(QuestionContext ctx, Kind kind) {
        String system = prompts.questionSystem();
        String user = prompts.questionUser(ctx);
        long seed = seedOf(ctx);
        long start = System.currentTimeMillis();

        String raw = gateway.callJson(system, user,
                props.getQuestionTemperature(), props.getQuestionMaxTokens(), props.getAnswerTimeoutMs());
        String reason = raw == null ? InterviewModelGateway.CODE_UNAVAILABLE : null;
        QuestionDraft draft = raw == null ? null : parseAndValidate(raw, kind, ctx);
        if (draft != null) {
            return draft;
        }

        if (raw != null) {
            // 拿到输出但不可用：温度 0 重试一次，这个场景重试确实有用
            reason = CODE_PARSE_FAILED;
            String retryUser = user + "\n\n【补充说明】上次输出无法解析。"
                    + "这次只输出一个 JSON 对象，不要代码块，不要任何解释文字。";
            String second = gateway.callJson(system, retryUser, 0.0d,
                    props.getQuestionMaxTokens(), props.getAnswerTimeoutMs());
            if (second != null) {
                draft = parseAndValidate(second, kind, ctx);
                if (draft != null) {
                    log.info("[interview] 出题重试成功 seq={} topic={} elapsed={}ms",
                            ctx.getSeq(), ctx.getTopic() == null ? "-" : ctx.getTopic().getCode(),
                            System.currentTimeMillis() - start);
                    return draft;
                }
            }
        }

        draft = fromBank(ctx, kind);
        log.warn("[interview] 出题降级到备用题库 code={} seq={} topic={} elapsed={}ms",
                reason, ctx.getSeq(),
                ctx.getTopic() == null ? "-" : ctx.getTopic().getCode(),
                System.currentTimeMillis() - start);
        return draft;
    }

    /**
     * 反问轮：固定题干，不调模型（PRD §5.4）。rubric 为空列表、不计分。
     *
     * @return 题目草稿
     */
    public QuestionDraft askBackDraft() {
        QuestionDraft draft = new QuestionDraft();
        draft.setQuestion("你有什么想问这家公司或这个岗位的？说说你最想了解的一件事。");
        draft.setPoints(new ArrayList<>());
        draft.setFallbackUsed(false);
        draft.setFollowup(false);
        return draft;
    }

    /**
     * 追问门槛判定（A5 / PRD §5.5）。
     *
     * <p>允许追问的两个条件（或关系）：
     * ① 回答字数 &lt; {@code min-answer-chars}；
     * ② 该题权重最高的 2 个考察点<b>全部</b> miss。
     * 配额：每主题位 &lt; {@code max-followup-per-topic} 且整场 &lt; {@code max-followup-total}。
     *
     * @param grade         该题评分结果，降级时为 null（此时只看字数）
     * @param parent        上一题轮次
     * @param followupUsed  该主题位已用追问次数
     * @param totalFollowup 整场已用追问次数
     * @return 追问或进入下一主题位
     */
    public NextAction decideFollowup(GradeResult grade, AiInterviewTurn parent,
                                     int followupUsed, int totalFollowup) {
        if (parent == null) {
            return NextAction.NEXT;
        }
        if (followupUsed >= props.getMaxFollowupPerTopic() || totalFollowup >= props.getMaxFollowupTotal()) {
            return NextAction.NEXT;
        }
        int chars = parent.getAnswerChars() == null ? 0 : parent.getAnswerChars();
        boolean tooShort = chars < props.getMinAnswerChars();
        boolean allMiss = isCoreAllMiss(grade, parent);
        return (tooShort || allMiss) ? NextAction.FOLLOWUP : NextAction.NEXT;
    }

    /**
     * 权重最高的两个考察点是否全 miss。判定缺失一律按 miss 算（拿不准就判 miss）。
     *
     * @param grade  评分结果
     * @param parent 上一题轮次
     * @return true 表示核心点全 miss
     */
    private boolean isCoreAllMiss(GradeResult grade, AiInterviewTurn parent) {
        if (grade == null || grade.getVerdicts() == null || grade.getVerdicts().isEmpty()) {
            return false;
        }
        List<RubricPoint> points = RubricPoint.parse(json, parent.getRubric());
        if (points.size() < 2) {
            return false;
        }
        Map<String, String> verdictByCode = new HashMap<>();
        for (GradeResult.Verdict v : grade.getVerdicts()) {
            if (v != null && v.getCode() != null) {
                verdictByCode.put(v.getCode(), v.getVerdict());
            }
        }
        List<RubricPoint> sorted = new ArrayList<>(points);
        sorted.sort(Comparator.comparing((RubricPoint p) ->
                p.getWeight() == null ? BigDecimal.ZERO : p.getWeight()).reversed());
        int checked = 0;
        for (RubricPoint p : sorted) {
            if (checked >= 2) {
                break;
            }
            String verdict = verdictByCode.get(p.getCode());
            if (!GradeResult.MISS.equals(verdict)) {
                return false;
            }
            checked++;
        }
        return checked == 2;
    }

    /**
     * 解析并校验模型输出。
     *
     * @param raw  模型原始输出
     * @param kind 主问题 / 追问
     * @param ctx  上下文
     * @return 合格草稿；任何一项不合格返回 null
     */
    private QuestionDraft parseAndValidate(String raw, Kind kind, QuestionContext ctx) {
        JsonNode node = json.readTree(raw);
        if (node == null || !node.hasNonNull("question")) {
            return null;
        }
        String question = node.get("question").asText("").trim();
        if (question.length() < MIN_QUESTION_LENGTH || question.length() > props.getMaxQuestionChars()) {
            return null;
        }
        JsonNode pointsNode = node.path("points");
        if (!pointsNode.isArray() || pointsNode.size() < RubricPoint.MIN_POINTS
                || pointsNode.size() > RubricPoint.MAX_POINTS) {
            return null;
        }
        List<RubricPoint> rawPoints = new ArrayList<>(pointsNode.size());
        Set<String> codes = new HashSet<>();
        for (JsonNode item : pointsNode) {
            RubricPoint p = new RubricPoint();
            p.setCode(item.path("code").asText(null));
            p.setPoint(item.path("point").asText(null));
            p.setWeight(item.hasNonNull("weight") ? item.get("weight").decimalValue() : null);
            if (p.getCode() == null || p.getCode().isBlank()
                    || p.getCode().length() > MAX_CODE_LENGTH
                    || p.getPoint() == null || p.getPoint().isBlank()
                    || p.getWeight() == null) {
                return null;
            }
            if (!codes.add(p.getCode())) {
                return null;
            }
            rawPoints.add(p);
        }
        List<RubricPoint> points = RubricPoint.normalize(rawPoints);
        if (points.size() < RubricPoint.MIN_POINTS || !RubricPoint.weightSumOk(points)) {
            return null;
        }
        QuestionDraft draft = new QuestionDraft();
        draft.setQuestion(question);
        draft.setPoints(points);
        draft.setFallbackUsed(false);
        draft.setFollowup(kind == Kind.FOLLOWUP);
        draft.setParentSeq(kind == Kind.FOLLOWUP ? ctx.getParentSeq() : null);
        draft.setFollowupReason(kind == Kind.FOLLOWUP ? ctx.getFollowupReason() : null);
        return draft;
    }

    /**
     * 从备用题库取题。
     *
     * @param ctx  上下文
     * @param kind 主问题 / 追问
     * @return 题目草稿
     */
    private QuestionDraft fromBank(QuestionContext ctx, Kind kind) {
        long seed = seedOf(ctx);
        Set<String> used = new HashSet<>();
        if (ctx.getAnsweredTurns() != null) {
            for (AiInterviewTurn t : ctx.getAnsweredTurns()) {
                if (t.getQuestion() != null) {
                    used.add(t.getQuestion());
                }
            }
        }
        if (kind == Kind.FOLLOWUP) {
            String answer = ctx.getParentAnswer() == null ? "" : ctx.getParentAnswer().trim();
            String head = answer.length() <= 12 ? answer : answer.substring(0, 12);
            QuestionDraft draft = bank.followup(head, seed);
            draft.setFollowup(true);
            draft.setParentSeq(ctx.getParentSeq());
            draft.setFollowupReason(ctx.getFollowupReason());
            return draft;
        }
        String topic = ctx.getTopic() == null
                ? InterviewTopic.TECH.getCode() : ctx.getTopic().getCode();
        return bank.pick(topic, seed, used, ctx.getJobCategory());
    }

    /**
     * 轮转种子：interviewId * 31 + seq。用 seq（而不是时间）保证同一场同一位次可复现。
     *
     * @param ctx 上下文
     * @return 种子
     */
    private long seedOf(QuestionContext ctx) {
        long interviewId = ctx.getInterviewId() == null ? 0L : ctx.getInterviewId();
        return interviewId * 31 + ctx.getSeq();
    }
}
