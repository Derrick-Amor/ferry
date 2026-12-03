package seb.ai.service;

import seb.ai.model.JobCriteria;

import java.util.List;

/**
 * 合并提问框之后的分流器：一句话该走学习答疑还是岗位咨询。
 *
 * <p><b>为什么不用模型判定。</b> 分流的代价必须接近零：它发生在每一次提问的最前面，
 * 如果为了判断「这句话是不是在问岗位」再调一次大模型，用户会先多等 0.5~1 秒，
 * 而这段时间没有任何产出。词表 + 硬条件的规则是瞬时的、可解释的，也能被单测钉住。
 *
 * <p><b>为什么不用一条大提示词同时干两件事。</b> 岗位咨询的价值在于「只按在架职位记录回答」，
 * 学习答疑的价值在于「不必有出处也能讲透」。合并提示词意味着放弃前者的事实约束——
 * 薪资、城市一旦由模型自由发挥就是编造招聘信息。所以链路仍是两条，只是入口合成一个。
 *
 * <p>判定分三层，从严到宽：
 * <ol>
 *   <li>带了上一轮引用的岗位 ID → 一定是追问岗位，直接走 RAG；</li>
 *   <li>命中强岗位词（岗位/职位/薪资/招聘/实习/岗…）→ 走 RAG；</li>
 *   <li>只命中弱信号（公司/企业/福利/应届…）时，需要两个以上才判为岗位问题——
 *       单个「公司」在学习类提问里也会出现，不足以定性。</li>
 * </ol>
 *
 * <p>此外还有一条否决规则：像「简历怎么写」「面试怎么准备」这种明显在问方法而不是问某条记录的问题，
 * 即使带了「实习」这类强词也回落到学习答疑，避免拿岗位库去回答写作方法。
 */
public final class QuestionRouter {

    /**
     * 强信号：出现任意一个，基本可以确定是在问岗位。
     *
     * <p>「岗」单字是刻意的：用户常说「算法岗」「后端岗」，不会是「岗位」两个字。
     */
    private static final List<String> STRONG_WORDS = List.of(
            "岗位", "职位", "招聘", "招人", "在招", "内推", "校招", "社招",
            "薪资", "工资", "月薪", "年薪", "待遇", "实习", "岗");

    /**
     * 弱信号：单个不足以判定，两个以上才认为是岗位问题。
     *
     * <p>这里刻意不收「工作」「职业」「经验」「要求」——它们在求职建议类提问里太常见
     * （「应届生找工作要注意什么」「项目经验怎么写」），收进来会把学习问题误判成岗位咨询。
     */
    private static final List<String> WEAK_WORDS = List.of(
            "公司", "企业", "应届", "福利", "期权", "五险一金", "双休", "加班",
            "学历", "远程");

    /** 「在问方法」的措辞 */
    private static final List<String> HOW_TO_WORDS = List.of(
            "怎么写", "如何写", "怎么准备", "如何准备", "怎么学", "如何学",
            "怎么回答", "如何回答", "怎么提升", "如何提升");

    /** 「在问方法」措辞要搭配的对象；只命中措辞不算，必须同时命中这里的一个词 */
    private static final List<String> HOW_TO_OBJECTS = List.of(
            "简历", "面试", "经历", "自我介绍", "项目", "笔试");

    private QuestionRouter() {
    }

    /**
     * 判断是否应当走岗位 RAG 链路。
     *
     * @param question      用户提问
     * @param criteria      已解析出的岗位硬条件（城市/方向/经验/实习），可为空
     * @param contextJobIds 上一轮回答引用到的岗位 ID，可为 null
     * @return true 表示按岗位咨询处理
     */
    public static boolean looksLikeJobQuestion(String question, JobCriteria criteria, List<Long> contextJobIds) {
        // 追问上一轮引用的岗位：指代已经有明确对象，不必再看这句话像不像岗位问题
        if (contextJobIds != null && !contextJobIds.isEmpty()) {
            return true;
        }
        if (question == null || question.isBlank()) {
            return false;
        }
        if (isHowToQuestion(question)) {
            return false;
        }
        if (STRONG_WORDS.stream().anyMatch(question::contains)) {
            return true;
        }
        // 「城市 + 方向」同时出现，即使一句里没写「岗位」二字，也基本是在问在招职位：
        // 「北京 后端 应届」这种省略写法很常见。
        // 只命中方向词不算——「Java 的多态怎么理解」也会解析出「后端开发」，
        // 那是学习问题，误判成岗位咨询会让助教拿着招聘记录去讲语言特性。
        if (criteria != null && criteria.getCity() != null && !criteria.getCategories().isEmpty()) {
            return true;
        }
        return WEAK_WORDS.stream().filter(question::contains).count() >= 2;
    }

    /**
     * 是不是「怎么写/怎么准备」这一类方法问题。
     *
     * @param question 提问
     * @return true 表示问的是方法，应该由学习助教来讲
     */
    private static boolean isHowToQuestion(String question) {
        boolean howTo = HOW_TO_WORDS.stream().anyMatch(question::contains);
        return howTo && HOW_TO_OBJECTS.stream().anyMatch(question::contains);
    }
}
