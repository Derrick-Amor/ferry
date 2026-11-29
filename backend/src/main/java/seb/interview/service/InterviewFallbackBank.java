package seb.interview.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import seb.interview.config.InterviewProperties;
import seb.interview.model.InterviewTopic;
import seb.interview.model.QuestionDraft;
import seb.interview.model.RubricPoint;
import seb.interview.support.InterviewJson;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 备用题库：模型两次都解析失败时的最后一道保险（P0-12 / A13）。
 *
 * <p><b>宁可在启动时炸，也不要上线后静默失效。</b> 兜底机制本身失效是最难发现的一类故障：
 * 平时模型正常，谁也不会去看题库；等到模型抽风的那天才发现题库缺一个 key，
 * 而那时候面试已经开不了场了。所以 {@link #afterPropertiesSet()} 校验不过直接
 * 抛 {@link IllegalStateException}，让应用启动失败并打印具体位置。
 *
 * <p>选题规则 {@code index = (interviewId * 31 + seq) % size}：
 * 同一场不会重复、不同场不会永远同一题。若算出来的题干本场已用过，
 * 就往后顺延（最多试 size 次）。
 */
@Service
public class InterviewFallbackBank implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(InterviewFallbackBank.class);

    /** 备用题库必须覆盖的四个主题位（ask_back 不走模型，不需要题库） */
    private static final List<String> REQUIRED_TOPICS = List.of("self_intro", "project", "tech", "match");

    /** 每个主题位最少题数 */
    private static final int MIN_PER_TOPIC = 2;

    /** 题库权重的允许误差 */
    private static final BigDecimal WEIGHT_TOLERANCE = new BigDecimal("0.011");

    /** 岗位类别占位符 */
    private static final String CATEGORY_PLACEHOLDER = "{jobCategory}";

    private final InterviewProperties props;
    private final InterviewJson json;
    private final ResourceLoader resourceLoader;

    /** 主题位 -> 题目列表 */
    private final Map<String, List<BankQuestion>> topics = new LinkedHashMap<>();

    /** 追问模板 */
    private final List<BankQuestion> followupTemplates = new ArrayList<>();

    public InterviewFallbackBank(InterviewProperties props, InterviewJson json, ResourceLoader resourceLoader) {
        this.props = props;
        this.json = json;
        this.resourceLoader = resourceLoader;
    }

    /**
     * 启动时加载并校验题库。
     *
     * <p>路径按候选顺序查找：配置值 → 配置值的上一级目录（本地 {@code cd backend && mvn spring-boot:run}
     * 时工作目录是 backend/，而文件在仓库根的 config/ 下）→ classpath。
     * 三条都不命中才抛异常：这在 docker 里等价于「挂载没生效」，必须响亮地失败。
     */
    @Override
    public void afterPropertiesSet() {
        List<String> candidates = resolveCandidates(props.getFallbackQuestions());
        Resource resource = null;
        String picked = null;
        for (String candidate : candidates) {
            Resource r = resourceLoader.getResource(candidate);
            if (r.exists()) {
                resource = r;
                picked = candidate;
                break;
            }
        }
        if (resource == null) {
            throw new IllegalStateException("备用题库不存在，已尝试：" + candidates
                    + "（ferry.ai.interview.fallback-questions）");
        }
        JsonNode root;
        try (InputStream in = resource.getInputStream()) {
            root = json.readTree(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("备用题库读取失败：" + picked, e);
        }
        if (root == null) {
            throw new IllegalStateException("备用题库不是合法 JSON：" + picked);
        }
        String location = picked;

        JsonNode topicsNode = root.path("topics");
        for (String code : REQUIRED_TOPICS) {
            JsonNode list = topicsNode.path(code);
            if (!list.isArray() || list.size() < MIN_PER_TOPIC) {
                throw new IllegalStateException("备用题库缺少主题位 " + code + " 或题数不足 "
                        + MIN_PER_TOPIC + "：" + location);
            }
            List<BankQuestion> questions = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                questions.add(readQuestion(list.get(i), "topics." + code + "[" + i + "]"));
            }
            topics.put(code, questions);
        }

        JsonNode followups = root.path("followupTemplates");
        if (followups.isArray()) {
            for (int i = 0; i < followups.size(); i++) {
                BankQuestion q = readQuestion(followups.get(i), "followupTemplates[" + i + "]");
                if (!q.question.contains("%s")) {
                    throw new IllegalStateException("备用追问模板缺少 %s 占位符：followupTemplates[" + i + "]");
                }
                followupTemplates.add(q);
            }
        }
        if (followupTemplates.isEmpty()) {
            throw new IllegalStateException("备用题库缺少 followupTemplates：" + location);
        }

        int total = 0;
        for (List<BankQuestion> list : topics.values()) {
            total += list.size();
        }
        log.info("[interview] 备用题库加载完成 topics={} questions={} followupTemplates={}",
                topics.size(), total, followupTemplates.size());
    }

    /**
     * 按主题位取一道没用过的题。
     *
     * @param topic       主题代码
     * @param seed        轮转种子（建议 interviewId * 31 + seq）
     * @param used        本场已用过的题干
     * @param jobCategory 岗位类别，用于替换 {@code {jobCategory}} 占位符
     * @return 题目草稿（fallbackUsed=true）
     */
    public QuestionDraft pick(String topic, long seed, Set<String> used, String jobCategory) {
        List<BankQuestion> list = topics.get(topic);
        if (list == null || list.isEmpty()) {
            // 校验保证了不会走到这里；真到了这一步说明 topics 被热改坏了，退到自我介绍的题
            list = topics.get(InterviewTopic.SELF_INTRO.getCode());
        }
        BankQuestion picked = choose(list, seed, used, jobCategory);
        return toDraft(picked, false, null, null);
    }

    /**
     * 取一条追问模板。
     *
     * @param answerHead 上一轮回答的前若干字，用于替换 {@code %s}
     * @param seed       轮转种子
     * @return 追问草稿（fallbackUsed=true）
     */
    public QuestionDraft followup(String answerHead, long seed) {
        int index = (int) Math.floorMod(seed, followupTemplates.size());
        BankQuestion template = followupTemplates.get(index);
        String head = answerHead == null || answerHead.isBlank() ? "你刚才说的内容" : answerHead.trim();
        QuestionDraft draft = toDraft(template, true, null, null);
        draft.setQuestion(String.format(template.question, head));
        return draft;
    }

    /**
     * 轮转选题，跳过本场已用过的题干。
     *
     * @param list        候选题目
     * @param seed        种子
     * @param used        已用题干
     * @param jobCategory 岗位类别
     * @return 选中的题目
     */
    private BankQuestion choose(List<BankQuestion> list, long seed, Set<String> used, String jobCategory) {
        int size = list.size();
        int start = (int) Math.floorMod(seed, size);
        for (int step = 0; step < size; step++) {
            BankQuestion candidate = list.get((start + step) % size);
            String question = replaceCategory(candidate.question, jobCategory);
            if (used == null || !used.contains(question)) {
                BankQuestion copy = new BankQuestion();
                copy.question = question;
                copy.points = candidate.points;
                return copy;
            }
        }
        BankQuestion fallback = list.get(start);
        BankQuestion copy = new BankQuestion();
        copy.question = replaceCategory(fallback.question, jobCategory);
        copy.points = fallback.points;
        return copy;
    }

    private String replaceCategory(String question, String jobCategory) {        if (question == null || !question.contains(CATEGORY_PLACEHOLDER)) {
            return question;
        }
        String value = jobCategory == null || jobCategory.isBlank() ? "该岗位" : jobCategory.trim();
        return question.replace(CATEGORY_PLACEHOLDER, value);
    }

    private QuestionDraft toDraft(BankQuestion source, boolean followup, Integer parentSeq, String reason) {
        QuestionDraft draft = new QuestionDraft();
        draft.setQuestion(source.question);
        draft.setPoints(RubricPoint.normalize(copyPoints(source.points)));
        draft.setFallbackUsed(true);
        draft.setFollowup(followup);
        draft.setParentSeq(parentSeq);
        draft.setFollowupReason(reason);
        return draft;
    }

    private List<RubricPoint> copyPoints(List<RubricPoint> points) {
        List<RubricPoint> copy = new ArrayList<>(points == null ? 0 : points.size());
        if (points != null) {
            for (RubricPoint p : points) {
                copy.add(new RubricPoint(p.getCode(), p.getPoint(), p.getWeight()));
            }
        }
        return copy;
    }

    /**
     * 读一道题并当场校验点数与权重和。
     *
     * @param node     题目节点
     * @param location 出错时打印的位置
     * @return 题目
     */
    private BankQuestion readQuestion(JsonNode node, String location) {
        String question = node.path("question").asText("").trim();
        if (question.isEmpty()) {
            throw new IllegalStateException("备用题库题目为空：" + location);
        }
        JsonNode pointsNode = node.path("points");
        if (!pointsNode.isArray()) {
            throw new IllegalStateException("备用题库题目缺少 points：" + location);
        }
        List<RubricPoint> points = new ArrayList<>(pointsNode.size());
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode item : pointsNode) {
            RubricPoint p = new RubricPoint();
            p.setCode(item.path("code").asText(null));
            p.setPoint(item.path("point").asText(null));
            p.setWeight(item.hasNonNull("weight") ? item.get("weight").decimalValue() : null);
            if (p.getCode() == null || p.getPoint() == null || p.getWeight() == null) {
                throw new IllegalStateException("备用题库考察点缺字段：" + location);
            }
            sum = sum.add(p.getWeight());
            points.add(p);
        }
        if (points.size() < RubricPoint.MIN_POINTS || points.size() > RubricPoint.MAX_POINTS) {
            throw new IllegalStateException("备用题库考察点数必须 3~4 个（当前 "
                    + points.size() + "）：" + location);
        }
        if (sum.subtract(BigDecimal.ONE).abs().compareTo(WEIGHT_TOLERANCE) > 0) {
            throw new IllegalStateException("备用题库权重和必须在 [0.99,1.01]（当前 "
                    + sum.setScale(2, RoundingMode.HALF_UP).toPlainString() + "）：" + location);
        }
        BankQuestion q = new BankQuestion();
        q.question = question;
        q.points = points;
        return q;
    }

    /** 题库里的一道题 */
    private static final class BankQuestion {
        private String question;
        private List<RubricPoint> points;
    }

    /**
     * 把配置路径展开成候选列表。
     *
     * @param location 配置值
     * @return 候选路径（按优先级）
     */
    private List<String> resolveCandidates(String location) {
        List<String> candidates = new ArrayList<>(3);
        if (location == null || location.isBlank()) {
            candidates.add("file:./config/interview-fallback-questions.json");
            return candidates;
        }
        candidates.add(location);
        String name = location.substring(location.lastIndexOf('/') + 1);
        if (location.startsWith("file:./")) {
            candidates.add("file:../" + location.substring("file:./".length()));
        }
        candidates.add("classpath:config/" + name);
        return candidates;
    }
}
