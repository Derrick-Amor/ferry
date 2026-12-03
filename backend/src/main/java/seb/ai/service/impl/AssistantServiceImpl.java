package seb.ai.service.impl;

import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import seb.ai.dto.AssistantChatDTO;
import seb.ai.model.ChunkHit;
import seb.ai.model.JobCriteria;
import seb.ai.service.AssistantService;
import seb.ai.service.JobQueryParser;
import seb.ai.service.KnowledgeRetrievalService;
import seb.ai.service.QuestionRouter;
import seb.ai.vo.CitationVO;
import seb.common.BusinessException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@link AssistantService} 的实现：两条链路，按 {@code scope} 分流。
 *
 * <p><b>为什么学习答疑不走 RAG。</b> 最初的实现对所有问题都先检索课程正文，
 * 检索不到就拒答。结果「Java 的多态怎么理解」这种最该被讲清楚的问题，
 * 因为生成课程正文时没写「多态」两个字，直接被判成「课程中没有相关内容」。
 * 这是把「必须有据可查」错当成了所有问答的前提——课程讲解的价值在于讲透，
 * 不在于只能引用原文。所以 tutor 链路不检索、不引用、不拒答。
 *
 * <p><b>为什么岗位咨询必须走 RAG。</b> 薪资、城市、学历、任职要求这些字段
 * 一旦由模型自由发挥，就是编造招聘信息。这类问题只有一个可信来源：
 * 系统里存着的那条岗位记录。所以 job 链路检索、重排、阈值拒答、带引用。
 *
 * <p>两条链路共用同一套 SSE 协议与前端组件，差别只在后端。
 */
@Service
public class AssistantServiceImpl implements AssistantService {

    private static final Logger log = LoggerFactory.getLogger(AssistantServiceImpl.class);

    /** 岗位检索的来源类型：1 课程章节 / 2 职位描述 */
    private static final int SOURCE_TYPE_JOB = 2;

    /** 岗位链路资料不足时的固定回答 */
    /** 与岗位完全无关时的引导语：放宽的是「问岗位但库里没有」，不是「什么都答」 */
    private static final String JOB_OFF_TOPIC_ANSWER =
            "我只回答与岗位、招聘相关的问题。想了解在招职位、薪资范围或任职要求，可以直接问我。";

    /** 连一条岗位记录都取不到时的兜底 */
    private static final String JOB_EMPTY_ANSWER =
            "系统里目前没有可用的岗位记录，暂时没法回答这个问题。";

    /** 「这句话是不是在问岗位」的词表。只用于区分「问岗位但库里没有」和「根本没问岗位」 */
    private static final List<String> JOB_INTENT_WORDS = List.of(
            "岗位", "职位", "招聘", "招人", "在招", "工作", "薪资", "工资", "待遇",
            "要求", "学历", "经验", "公司", "企业", "实习", "校招", "应届",
            "福利", "期权", "股票", "远程", "办公", "面试", "简历", "职业");

    /** 摘要长度 */
    private static final int EXCERPT_LEN = 120;

    /** 场景提示的最大长度，防止前端塞进超长文本干扰提示词 */
    private static final int CONTEXT_MAX = 60;

    /** 指代词：命中则说明这一问很可能在追问上一轮 */
    private static final Set<String> FOLLOW_UP_TOKENS = Set.of("它", "这个", "那个", "这些", "那些", "还有", "呢");

    /**
     * 明确的指代词：只有命中它，才把检索范围收窄到上一轮引用的岗位。
     *
     * <p>比 {@link #FOLLOW_UP_TOKENS} 窄：「还有」「呢」只是语气，
     * 「RAG 应用工程师呢」里有「呢」却是一个新对象，收窄范围就查不到它。
     */
    private static final Set<String> REFERENT_TOKENS = Set.of(
            "它", "这个", "那个", "该岗位", "这岗位", "这条", "这家", "那家", "此岗位");

    /** 列清单类提问的标志词 */
    private static final List<String> LISTING_WORDS = List.of(
            "有哪些", "哪些", "都有什么", "有什么岗", "岗位列表", "都有啥");

    /**
     * 问「某条记录的具体属性」的词。
     *
     * <p>「广东的岗位」是清单，「广东岗位的薪资要求」不是——后者要的是解析，
     * 不是枚举。命中这些词就不走拼装清单，免得答非所问。
     */
    private static final List<String> ANALYSIS_WORDS = List.of(
            "最高", "最低", "哪个", "哪家", "哪条", "适合", "推荐", "对比", "比较",
            "区别", "怎么样", "如何", "为什么", "前景", "要求", "职责", "做什么",
            "工作内容", "薪资", "工资", "待遇", "多少钱", "学历", "经验", "几年");

    @Resource
    private ChatClient.Builder chatClientBuilder;

    @Resource
    private KnowledgeRetrievalService knowledgeRetrievalService;

    @Resource
    private JobQueryParser jobQueryParser;

    @Value("${ferry.ai.retrieve-top-k:8}")
    private int topK;

    @Value("${ferry.ai.job-retrieve-top-k:60}")
    private int jobTopK;

    @Value("${ferry.ai.rerank-top-n:4}")
    private int topN;

    /** 「深圳有哪些岗位」这类列清单提问交给模型的条数；比普通问答宽，否则只能列出前 4 条 */
    @Value("${ferry.ai.job-list-top-n:15}")
    private int jobListTopN;

    /** 重排分的拒答阈值（岗位场景标定） */
    @Value("${ferry.ai.reject-score-threshold:0.38}")
    private double rejectScoreThreshold;

    /** 重排不可用时退回向量分的拒答阈值 */
    @Value("${ferry.ai.reject-vector-threshold:0.55}")
    private double rejectVectorThreshold;

    @Value("${ferry.ai.chat-model:Qwen/Qwen2.5-7B-Instruct}")
    private String chatModel;

    /** 单次提问的字符上限。不是产品限制，是模型上下文决定的保护线 */
    @Value("${ferry.ai.max-question-chars:20000}")
    private int maxQuestionChars;

    /** 历史对话的总字符预算，超出时丢弃更早的轮次 */
    @Value("${ferry.ai.history-char-budget:12000}")
    private int historyCharBudget;

    @Override
    public Session prepare(AssistantChatDTO dto) {
        // 长度保护放在这里而不是 DTO 注解上：上限要能配置，
        // 而 Bean Validation 的注解只能写常量。
        String question = dto.getQuestion();
        if (question != null && question.length() > maxQuestionChars) {
            throw new BusinessException("单次提问过长（上限 " + maxQuestionChars
                    + " 字），请分段提问");
        }
        String scope = dto.getScope();
        if (AssistantChatDTO.SCOPE_JOB.equals(scope)) {
            return prepareJob(dto);
        }
        // auto（以及未传 scope 的老客户端）：按问题内容分流。
        // 两条链路的差别不只是「有没有引用」，而是「允不允许模型自由发挥」，
        // 所以分流必须发生在调用模型之前，不能生成完再补引用。
        if (AssistantChatDTO.SCOPE_AUTO.equals(scope) || scope == null || scope.isBlank()) {
            JobCriteria criteria = jobQueryParser.parse(question);
            boolean job = QuestionRouter.looksLikeJobQuestion(question, criteria, dto.getContextJobIds());
            log.info("[assistant] scope=auto → {} 问题长度={}", job ? "job" : "tutor",
                    question == null ? 0 : question.length());
            return job ? prepareJob(dto, criteria) : prepareTutor(dto);
        }
        return prepareTutor(dto);
    }

    // ------------------------------------------------------------------
    // 学习答疑：生成式
    // ------------------------------------------------------------------

    /**
     * 学习答疑：不检索、不拒答。
     *
     * @param dto 请求
     * @return 会话（引用恒为空）
     */
    private Session prepareTutor(AssistantChatDTO dto) {
        String context = sanitize(dto.getContext());
        log.info("[assistant] scope=tutor context={}", context == null ? "-" : context);

        ChatClient.ChatClientRequestSpec spec = chatClientBuilder.build()
                .prompt()
                .system(buildTutorPrompt(context));

        List<Message> history = toMessages(dto.getHistory(), false);
        if (!history.isEmpty()) {
            spec.messages(history);
        }
        spec.user(dto.getQuestion());

        Flux<String> answer = spec.stream().content().timeout(Duration.ofSeconds(90));
        return new Session(List.of(), answer, false, 0, 0d, chatModel, AssistantChatDTO.SCOPE_TUTOR);
    }

    /**
     * 学习助教的提示词。
     *
     * <p>这里刻意不写「只根据资料回答」——那正是上一版的问题。
     * 但也不能放任模型胡说：教学场景里讲错一个概念，比说「我不确定」有害得多，
     * 所以第 2 条要求它区分「确定」与「可能有版本差异」，并且禁止编造 API 与版本号。
     *
     * @param context 场景提示，可为 null
     * @return system prompt
     */
    private String buildTutorPrompt(String context) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("你是「渡口 Ferry」的学习助教，面向正在学编程、准备找工作的学生。\n\n")
                .append("回答要求：\n")
                .append("1. 先给结论，再展开解释；需要时给一个最小可运行的例子，别堆砌大段代码。\n")
                .append("2. 可以用你自己的知识，但要区分「确定的」和「可能有版本差异的」；")
                .append("不确定就直说「这点我不确定」，不要编造 API、版本号、公司数据。\n")
                .append("3. 学生问概念（多态、闭包、索引、依赖注入）时，讲清「为什么」和「什么时候用」，")
                .append("不要只背定义。\n")
                .append("4. 用中文。长度看问题难度：概念解释 200~500 字，代码题可以更长。\n")
                .append("5. 用户可能在追问上一轮（「那它呢」「再举个例子」「刚才那个说的不对」），")
                .append("先结合上文判断他指的是什么再回答；上文里没有的信息不要假装记得，")
                .append("不确定就问他指的是哪一段。\n")
                .append("6. 不要写「根据资料」「综上所述」这类套话。\n")
                .append("7. 问题与编程学习、求职无关时，礼貌地把话题带回来，不要长篇闲聊。\n");
        if (context != null) {
            sb.append("\n背景：用户当前在学「").append(context)
                    .append("」。回答时可以结合这个背景挑重点，但不必强行联系。\n");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 岗位咨询：RAG
    // ------------------------------------------------------------------

    /**
     * 岗位咨询：检索 → 重排 → 阈值拒答 → 带引用生成。
     *
     * @param dto 请求
     * @return 会话
     */
    private Session prepareJob(AssistantChatDTO dto) {
        return prepareJob(dto, jobQueryParser.parse(dto.getQuestion()));
    }

    /**
     * 岗位咨询主流程。
     *
     * @param dto      请求
     * @param criteria 已解析出的硬条件；auto 分流时已经算过一次，这里复用避免重复解析
     * @return 会话
     */
    private Session prepareJob(AssistantChatDTO dto, JobCriteria criteria) {
        String question = dto.getQuestion();
        String query = buildRetrievalQuery(question, dto.getHistory());
        boolean followUp = isFollowUp(question, dto.getHistory());

        // 最后一道边界：与岗位完全无关的提问不硬答。
        // 放宽的是「问岗位但库里没对上」，不是「问什么答什么」——
        // 否则「今天天气」也会被塞一堆岗位记录。
        if (!followUp && !criteria.hasAny() && !hasJobIntent(question)) {
            log.info("[assistant] scope=job 非岗位提问，引导");
            return new Session(List.of(), Flux.just(JOB_OFF_TOPIC_ANSWER), true, 0, 0d, chatModel,
                    AssistantChatDTO.SCOPE_JOB);
        }

        // 追问带了上一轮引用的岗位：把检索限定在这几条里，让「它」有确定指代。
        //
        // 这里曾经只看「有没有带 jobId」，不看这句话有没有指代——于是「深圳有哪些岗位」
        // 之后再问「RAG 应用工程师呢」，范围被锁死在上一轮的 3 条里，模型据此断言
        // 「深圳只有 AI Agent 一条」。8 条深圳岗位都在库里，是候选集被人为缩小了。
        // 现在只有出现「它 / 这个 / 这家」这类指代词才收起范围；问一个新名字就是新检索。
        List<Long> contextJobIds = dto.getContextJobIds();
        boolean bounded = contextJobIds != null && !contextJobIds.isEmpty() && hasReferent(question);

        // 列清单类提问（「有哪些岗位」）需要看到更全的候选，否则只能列出 4 条
        int answerTopN = isListingQuestion(question) ? Math.max(topN, jobListTopN) : topN;

        List<ChunkHit> hits;
        int totalMatched;
        if (bounded) {
            hits = knowledgeRetrievalService.retrieve(query, SOURCE_TYPE_JOB, null,
                    contextJobIds, jobTopK, answerTopN);
            totalMatched = hits.size();
        } else {
            KnowledgeRetrievalService.Retrieval retrieval = knowledgeRetrievalService.retrieveDetailed(
                    query, SOURCE_TYPE_JOB, criteria, null, jobTopK, answerTopN);
            hits = retrieval.hits();
            totalMatched = retrieval.total();
        }
        JobAnswerMode mode = JobAnswerMode.EXACT;

        // 上下文里的岗位可能已下架/被删：退回正常检索，别让追问直接失答
        if (hits.isEmpty() && bounded) {
            log.info("[assistant] scope=job 上下文岗位无命中，退回全库检索 ctx={}", contextJobIds);
            KnowledgeRetrievalService.Retrieval retrieval = knowledgeRetrievalService.retrieveDetailed(
                    query, SOURCE_TYPE_JOB, criteria, null, jobTopK, answerTopN);
            hits = retrieval.hits();
            totalMatched = retrieval.total();
            bounded = false;
        }

        // 条件太严导致空集：摘掉硬条件再取一次，用来说明「没有完全符合的，但库里有这些」。
        // 原来这种情况直接拒答，等于把「条件不符」和「没有岗位」混成一件事。
        if (hits.isEmpty() && criteria.hasAny()) {
            KnowledgeRetrievalService.Retrieval retrieval = knowledgeRetrievalService.retrieveDetailed(
                    query, SOURCE_TYPE_JOB, null, null, jobTopK, answerTopN);
            hits = retrieval.hits();
            totalMatched = retrieval.total();
            mode = JobAnswerMode.NO_EXACT_MATCH;
        }
        if (hits.isEmpty()) {
            log.info("[assistant] scope=job 库里无任何岗位记录 条件={}", criteria);
            return new Session(List.of(), Flux.just(JOB_EMPTY_ANSWER), true, 0, 0d, chatModel,
                    AssistantChatDTO.SCOPE_JOB);
        }

        double topScore = rawTopScore(hits.get(0));
        // 没有硬条件、相关度又低：仍然作答，但要求模型先声明不确定。
        // 阈值从「闸门」降级成「语气」——它衡量的是像不像，不是该不该答。
        if (!criteria.hasAny() && shouldReject(hits)) {
            mode = JobAnswerMode.LOW_CONFIDENCE;
        }

        // 「深圳有哪些岗位」这类枚举型提问，命中的就是完整候选集，答案本身是一张清单。
        // 这里**不交给模型**：7B 模型转述十几条记录时会漏条，甚至断言「广东只有深圳」——
        // 用户报过两次。按记录拼装是确定性的，还能把城市分布一起说清楚。
        // 只有「候选集是完整的」时候才这么做——没有硬条件时召回本来就只是一部分，拼装会撒谎。
        if (mode == JobAnswerMode.EXACT && !bounded && criteria.hasAny() && isListingQuestion(question)) {
            hits = groupByCity(hits);
            List<CitationVO> listCitations = new ArrayList<>(hits.size());
            for (ChunkHit hit : hits) {
                listCitations.add(toCitation(hit));
            }
            String text = buildJobListAnswer(hits, criteria, totalMatched);
            log.info("[assistant] 列清单按记录拼装 {} 条（候选 {} 条）", listCitations.size(), totalMatched);
            return new Session(listCitations, Flux.just(text), false, hits.size(), topScore, chatModel,
                    AssistantChatDTO.SCOPE_JOB);
        }

        List<CitationVO> citations = new ArrayList<>(hits.size());
        for (ChunkHit hit : hits) {
            citations.add(toCitation(hit));
        }
        log.info("[assistant] scope=job 作答 模式={} 追问={} 引用={} 条 top={}",
                mode, followUp, citations.size(), String.format("%.4f", topScore));

        ChatClient.ChatClientRequestSpec spec = chatClientBuilder.build()
                .prompt()
                .system(buildJobPrompt(hits, mode, criteria, followUp, totalMatched, isListingQuestion(question)));

        List<Message> history = toMessages(dto.getHistory(), true);
        if (!history.isEmpty()) {
            spec.messages(history);
        }
        spec.user(question);

        Flux<String> answer = spec.stream().content().timeout(Duration.ofSeconds(90));
        return new Session(citations, answer, false, hits.size(), topScore, chatModel,
                AssistantChatDTO.SCOPE_JOB);
    }

    /**
     * 本次回答处于哪种「放宽」状态。
     */
    private enum JobAnswerMode {
        /** 条件命中，照常作答 */
        EXACT,
        /** 没有完全符合条件的岗位，改为「说明差异 + 列出最接近的」 */
        NO_EXACT_MATCH,
        /** 没有硬条件且相关度偏低，回答但要声明不确定 */
        LOW_CONFIDENCE
    }

    /**
     * 是不是一句追问。
     *
     * <p>判定与 {@code buildRetrievalQuery} 保持一致：有历史、且（短句 或 含指代词）。
     * 追问不再用相关度阈值否决——「那它呢？」这种句子和任何岗位都不像，
     * 拿它当闸门是错配（HANDOFF §五 第 14 条实测过疑问句分数系统性偏低）。
     *
     * @param question 当前提问
     * @param history  历史对话
     * @return true 表示这是追问
     */
    private boolean isFollowUp(String question, List<AssistantChatDTO.Turn> history) {
        if (history == null || history.isEmpty() || question == null) {
            return false;
        }
        String q = question.trim();
        return q.length() <= 15 || FOLLOW_UP_TOKENS.stream().anyMatch(q::contains);
    }

    /**
     * 按城市分组重排命中：同一城市的记录放在一起，城市之间按条数从多到少。
     *
     * <p>清单要能一眼看出「广州 5 条、深圳 8 条」，交错排列会让用户以为只有眼前这几个城市。
     *
     * @param hits 命中（已按相关度排序）
     * @return 分组后的新列表
     */
    List<ChunkHit> groupByCity(List<ChunkHit> hits) {
        Map<String, List<ChunkHit>> byCity = new LinkedHashMap<>();
        for (ChunkHit hit : hits) {
            byCity.computeIfAbsent(cityOf(hit), k -> new ArrayList<>()).add(hit);
        }
        List<String> order = new ArrayList<>(byCity.keySet());
        order.sort((a, b) -> {
            int bySize = Integer.compare(byCity.get(b).size(), byCity.get(a).size());
            return bySize != 0 ? bySize : a.compareTo(b);
        });
        List<ChunkHit> grouped = new ArrayList<>(hits.size());
        for (String city : order) {
            grouped.addAll(byCity.get(city));
        }
        return grouped;
    }

    /**
     * 把命中记录拼成一份完整清单。
     *
     * <p>这不是「绕过 AI」：用户问「有哪些」，答案就是这批记录本身，
     * 让模型转述一遍只会增加漏条与编造的空间。引用的编号与 {@code hits} 顺序一一对应，
     * 前端照常能点开来源。
     *
     * <p>包级可见：纯函数，单测直接验证「一条不漏、编号连续、城市分组正确」。
     *
     * @param hits         命中（已按城市分组）
     * @param criteria     硬条件，用于还原用户的说法
     * @param totalMatched 符合条件的总数（可能大于 hits 的条数）
     * @return 回答正文
     */
    String buildJobListAnswer(List<ChunkHit> hits, JobCriteria criteria, int totalMatched) {
        Map<String, Integer> cityCounts = new LinkedHashMap<>();
        for (ChunkHit hit : hits) {
            cityCounts.merge(cityOf(hit), 1, Integer::sum);
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append(scopeText(criteria)).append("目前在架的岗位共 ").append(totalMatched).append(" 条");
        if (cityCounts.size() > 1) {
            List<String> parts = new ArrayList<>(cityCounts.size());
            cityCounts.forEach((city, count) -> parts.add(city + " " + count + " 条"));
            sb.append("（").append(String.join(" · ", parts)).append("）");
        }
        sb.append("：\n\n");

        // 只命中一个城市、且用户就问的那个城市时，标题已经说了「深圳…」，
        // 再来一行「**深圳**」是废话；跨城市或没限定城市时才需要分组标题。
        boolean showCityHeader = cityCounts.size() > 1 || "全部城市".equals(scopeText(criteria));
        String lastCity = null;
        for (int i = 0; i < hits.size(); i++) {
            ChunkHit hit = hits.get(i);
            String city = cityOf(hit);
            if (showCityHeader && !city.equals(lastCity)) {
                if (lastCity != null) {
                    sb.append('\n');
                }
                sb.append("**").append(city).append("**\n");
                lastCity = city;
            }
            sb.append("- ").append(hit.getTitle());
            if (hit.getSalary() != null && !hit.getSalary().isBlank()) {
                sb.append(" · ").append(hit.getSalary());
            }
            sb.append(" [").append(i + 1).append("]\n");
        }

        if (totalMatched > hits.size()) {
            sb.append("\n另有 ").append(totalMatched - hits.size())
                    .append(" 条没有展开，可以加一个方向或薪资条件再问我。\n");
        } else {
            sb.append("\n以上是全部 ").append(hits.size()).append(" 条。\n");
        }
        sb.append("想看某一条的具体要求，接着问「它的学历要求」或「它的岗位职责」就行。");
        return sb.toString();
    }

    /** 条件里用户说的地区/城市；没说时用「全部城市」 */
    private String scopeText(JobCriteria criteria) {
        if (criteria.getCity() != null && !criteria.getCity().isBlank()) {
            return criteria.getCity();
        }
        return "全部城市";
    }

    /** 城市缺失时统一落到「城市未填」，避免分组里出现 null 键 */
    private String cityOf(ChunkHit hit) {
        return hit.getCity() == null || hit.getCity().isBlank() ? "城市未填" : hit.getCity();
    }

    /**
     * 这句话有没有明确指代。
     *
     * @param question 提问
     * @return true 表示在说「它 / 这个 / 这家」
     */
    private boolean hasReferent(String question) {
        if (question == null) {
            return false;
        }
        return REFERENT_TOKENS.stream().anyMatch(question::contains);
    }

    /**
     * 是不是在让系统「列清单」。
     *
     * <p>这类问题需要看到更全的候选：只给 4 条，回答就只说 4 个，
     * 用户会以为库里只有 4 个。
     *
     * @param question 提问
     * @return true 表示在问有哪些
     */
    boolean isListingQuestion(String question) {
        if (question == null) {
            return false;
        }
        if (LISTING_WORDS.stream().anyMatch(question::contains)) {
            return true;
        }
        // 「广东的岗位」「广东岗位」这种省略问法，其实也是在要清单。
        // 但只要句子里在问某个具体属性（要求/薪资/职责/最高…），
        // 就说明用户要的是分析而不是枚举，交回模型。
        boolean mentionsJob = question.contains("岗位") || question.contains("职位");
        return mentionsJob && ANALYSIS_WORDS.stream().noneMatch(question::contains);
    }

    /**
     * 问题里是否出现岗位相关的词。
     *
     * @param question 提问
     * @return true 表示在问岗位相关的事
     */
    private boolean hasJobIntent(String question) {
        if (question == null) {
            return false;
        }
        return JOB_INTENT_WORDS.stream().anyMatch(question::contains);
    }

    /**
     * 把硬条件写成人话，供「没有完全符合」那一段使用。
     *
     * @param criteria 条件
     * @return 形如「城市=杭州，方向=后端开发」
     */
    private static String describeCriteria(JobCriteria criteria) {
        List<String> parts = new ArrayList<>();
        if (!criteria.getCities().isEmpty()) {
            parts.add("城市=" + String.join("/", criteria.getCities()));
        } else if (criteria.getCity() != null && !criteria.getCity().isBlank()) {
            parts.add("城市=" + criteria.getCity());
        }
        if (!criteria.getCategories().isEmpty()) {
            parts.add("方向=" + String.join("/", criteria.getCategories()));
        }
        if (criteria.getExperience() != null && !criteria.getExperience().isBlank()) {
            parts.add("经验=" + criteria.getExperience());
        }
        if (criteria.isInternOnly()) {
            parts.add("只要实习");
        }
        return parts.isEmpty() ? "（无硬条件）" : String.join("，", parts);
    }

    /**
     * 岗位顾问的提示词。
     *
     * <p>规则只有一条核心：<b>记录里没有的字段不许猜</b>。
     * 招聘信息的特点是「差一个字都不算数」——薪资少写 5k、城市写错，
     * 对用户就是误导。所以宁可拒答，也不允许用行业常识补全。
     *
     * @param hits 命中的岗位块
     * @return system prompt
     */
    private String buildJobPrompt(List<ChunkHit> hits, JobAnswerMode mode, JobCriteria criteria,
                                  boolean followUp, int totalMatched, boolean listing) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("你是「渡口 Ferry」的岗位顾问。你可以像正常的对话助手一样和用户来回讨论，")
                .append("但事实只能来自下面提供的岗位记录：不能用记录以外的信息，也不能用行业常识补全。\n\n")
                .append("事实规则（必须遵守）：\n")
                .append("1. 提到某个具体岗位时，句末标引用编号，写成「…… [1]」；对比多条写「…… [1][2]」。\n")
                .append("2. 编号只能是记录里出现过的 [1]~[").append(hits.size()).append("]，不许编造。\n")
                .append("3. 记录里没有的字段（薪资、城市、学历、经验、公积金、团队规模、加班情况等），")
                .append("不要猜，直接说「这条记录里没有写」。也不许用「通常」「一般来说」「这类岗位一般」")
                .append("「行业惯例」这类说法补全——换个马甲一样是猜。\n")
                // 用户报过：「广东省内有哪些岗位」时模型把成都算进了广东。
                // 省份归属是模型的常识，不是库里的字段，必须禁止它自己推断。
                .append("4. 城市与省份归属只能照抄记录里的「城市」字段。不要根据常识判断某个城市属于哪个省，")
                .append("也不要把记录之外的城市说成在用户问的范围内；记录里没有用户要的地区，就直说没检索到。\n")
                .append("5. 可以做判断和建议（比如哪条更适合应届生），但要说明依据是记录里的哪几个字段。\n")
                // 用户报过：追问时只看到 1 条记录，模型就说「深圳只有这一个岗位」。
                .append("6. 你只看到本次检索到的记录，不要说「库里只有」「没有别的岗位」这类结论；")
                .append("要描述范围时，说「我检索到的记录里」。\n")
                .append("7. 用中文。普通问答控制在 300 字以内；列清单时可以更长，但一条记录只占一行，")
                .append("不要每条都展开描述。\n\n")
                .append("对话规则：\n")
                .append(followUp
                        ? "8. 用户在追问。接着上文回答，不要要求他重复已经说过的条件。\n"
                        : "8. 这是新问题，可以正常展开。\n")
                .append("9. 指代不明时（比如「它」可能指多条岗位），先问清是哪一条，不要自己挑一个。\n\n");

        if (mode == JobAnswerMode.NO_EXACT_MATCH) {
            sb.append("本轮没有完全符合用户条件的记录（用户条件：")
                    .append(describeCriteria(criteria)).append("）。\n")
                    .append("请这样组织回答：先说「没有完全符合").append(describeCriteria(criteria))
                    .append("的岗位」，再列出下面最接近的记录，并逐条说明差在哪个条件上。")
                    .append("不要把不符合的说成符合。\n\n");
        } else if (mode == JobAnswerMode.LOW_CONFIDENCE) {
            sb.append("下面这些记录与问题的相关度不高。请先声明「我检索到的记录里没有特别对口的」，")
                    .append("再基于记录回答确实能回答的部分；不要为了凑答案把不相关的说成相关。\n\n");
        }

        // 命中总数与给出条数不一致时必须说清楚，否则用户会以为只有这几条
        if (listing) {
            sb.append("本次检索到 ").append(totalMatched).append(" 条符合条件的岗位，下面给出 ")
                    .append(hits.size()).append(" 条记录。\n")
                    .append("请把下面这 ").append(hits.size()).append(" 条**全部**逐条列出")
                    .append("（岗位名 + 公司 + 城市 + 薪资，一条一行），不要只列前几条；列清单不受 300 字限制。");
            if (totalMatched > hits.size()) {
                sb.append("最后补一句「还有 ").append(totalMatched - hits.size())
                        .append(" 条未展开，可到职位页按条件筛选」。\n\n");
            } else {
                sb.append("\n\n");
            }
        } else if (totalMatched > hits.size()) {
            sb.append("本次共检索到 ").append(totalMatched)
                    .append(" 条符合条件的在架岗位，下面列出最相关的 ").append(hits.size()).append(" 条。")
                    .append("请在回答里说明还有更多，并建议用户到职位页按城市/方向筛选。\n\n");
        }

        sb.append("岗位记录：\n");
        for (int i = 0; i < hits.size(); i++) {
            ChunkHit hit = hits.get(i);
            sb.append('[').append(i + 1).append("] 《").append(hit.getTitle()).append("》\n")
                    .append(hit.getContent()).append("\n\n");
        }
        return sb.toString();
    }

    /**
     * 构造检索用的 query。
     *
     * <p>多轮对话有个绕不开的问题：用户第二句往往只有「那它呢」四个字，
     * 直接拿去做向量检索，召回的基本是噪声。这里用「短问句或含指代词」作为追问信号，
     * 命中就把上一轮问题拼在前面。
     *
     * @param question 当前问题
     * @param history  历史对话
     * @return 检索用 query
     */
    private String buildRetrievalQuery(String question, List<AssistantChatDTO.Turn> history) {
        String current = question == null ? "" : question.trim();
        if (history == null || history.isEmpty()) {
            return current;
        }
        String lastUser = null;
        for (int i = history.size() - 1; i >= 0; i--) {
            AssistantChatDTO.Turn turn = history.get(i);
            if (turn != null && "user".equals(turn.getRole())
                    && turn.getContent() != null && !turn.getContent().isBlank()) {
                lastUser = turn.getContent().trim();
                break;
            }
        }
        if (lastUser == null) {
            return current;
        }
        boolean followUp = current.length() <= 15 || FOLLOW_UP_TOKENS.stream().anyMatch(current::contains);
        if (!followUp) {
            return current;
        }
        return lastUser + " " + current;
    }

    /**
     * 是否拒答。有重排分时用重排阈值，否则退回向量阈值——
     * 两套阈值不能混用：0.38 对向量分来说意味着「几乎全部放行」。
     *
     * @param hits 命中列表（按相关度降序）
     * @return true 表示资料不足
     */
    private boolean shouldReject(List<ChunkHit> hits) {
        ChunkHit top = hits.get(0);
        boolean hasRerank = top.getRerankScore() != null;
        return rawTopScore(top) < (hasRerank ? rejectScoreThreshold : rejectVectorThreshold);
    }

    /**
     * 取最高分：优先重排分，没有重排分时退回向量分。
     *
     * @param hit 首条命中
     * @return 分数，缺失时为 0
     */
    private double rawTopScore(ChunkHit hit) {
        Double score = hit.getRerankScore() != null ? hit.getRerankScore() : hit.getVectorScore();
        return score == null ? 0d : score;
    }

    /**
     * 把前端带来的历史转成 Spring AI 的消息。
     *
     * @param history       历史对话
     * @param stripCitations 是否剥掉 [1][2]。只在岗位链路开启：
     *                       上一轮的编号指向上一轮的岗位记录，留着会让模型以为当前也有这些编号；
     *                       而学习答疑里的方括号可能是代码（arr[1]），不能动。
     * @return 消息列表
     */
    // 包级可见：纯函数，单测直接调用。历史裁剪出过 bug（HANDOFF §18），
    // 用反射去测反而会把断言绑在方法名上，改名时静默失效。
    List<Message> toMessages(List<AssistantChatDTO.Turn> history, boolean stripCitations) {
        List<Message> messages = new ArrayList<>();
        if (history == null || history.isEmpty()) {
            return messages;
        }

        // 从最新一条往前收，累计超过预算就停手：丢掉的是最老的上下文，
        // 而不是简单砍数组头——那样会把「刚刚才说过的话」砍掉，追问直接断片。
        List<AssistantChatDTO.Turn> kept = new ArrayList<>();
        int used = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            AssistantChatDTO.Turn turn = history.get(i);
            if (turn == null || turn.getContent() == null || turn.getContent().isBlank()) {
                continue;
            }
            int len = turn.getContent().length();
            // kept 为空时无条件收下：宁可超一点预算，也不能把最后一轮丢了
            if (!kept.isEmpty() && used + len > historyCharBudget) {
                break;
            }
            used += len;
            kept.add(turn);
        }
        if (kept.size() < history.size()) {
            log.debug("[assistant] 历史按预算裁剪：{} 条 → {} 条（{} 字）",
                    history.size(), kept.size(), used);
        }
        // 收的时候是倒序，还原成时间正序
        java.util.Collections.reverse(kept);

        for (AssistantChatDTO.Turn turn : kept) {
            String content = turn.getContent().trim();
            if ("assistant".equals(turn.getRole())) {
                String text = stripCitations ? content.replaceAll("\\[\\d{1,2}]", "").trim() : content;
                messages.add(new AssistantMessage(text));
            } else {
                messages.add(new UserMessage(content));
            }
        }
        return messages;
    }

    /**
     * 命中块 → 引用条目。
     *
     * @param hit 命中
     * @return 引用
     */
    private CitationVO toCitation(ChunkHit hit) {
        return CitationVO.builder()
                .chunkId(hit.getChunkId())
                .docId(hit.getDocId())
                .chunkNo(hit.getChunkNo())
                .title(hit.getTitle())
                .sourceType(hit.getSourceType())
                .jobId(hit.getJobId())
                .score(hit.getRerankScore() != null ? hit.getRerankScore() : hit.getVectorScore())
                .excerpt(excerpt(hit.getContent()))
                .content(hit.getContent())
                .build();
    }

    /**
     * 生成摘要：去掉 Markdown 标题标记、压平空白，超长截断。
     *
     * @param content 块原文
     * @return 摘要
     */
    private String excerpt(String content) {
        if (content == null) {
            return "";
        }
        String text = content.replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("\\s+", " ")
                .trim();
        return text.length() <= EXCERPT_LEN ? text : text.substring(0, EXCERPT_LEN) + "…";
    }

    /**
     * 清洗场景提示：去掉换行与控制字符，防止它被当成额外的指令行。
     *
     * @param context 原始值
     * @return 清洗后的值；空字符串返回 null
     */
    private String sanitize(String context) {
        if (context == null) {
            return null;
        }
        String text = context.replaceAll("[\\r\\n\\t]", " ").trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() <= CONTEXT_MAX ? text : text.substring(0, CONTEXT_MAX);
    }
}
