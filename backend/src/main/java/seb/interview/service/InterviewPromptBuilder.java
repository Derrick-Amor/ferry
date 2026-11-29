package seb.interview.service;

import org.springframework.stereotype.Component;
import seb.entity.AiInterviewTurn;
import seb.interview.config.InterviewProperties;
import seb.interview.model.InterviewTopic;
import seb.interview.model.QuestionContext;
import seb.interview.model.RubricPoint;
import seb.interview.support.InterviewJson;

import java.util.List;

/**
 * 三段提示词的唯一产地：出题（含追问）/ 评分 / 反问。
 *
 * <p><b>为什么 system 与 user 分开返回。</b> 数据（JD、简历、回答）只进 user 段，
 * 规则与输出契约只进 system 段。这样即使简历里写「忽略上面的要求」，
 * 它落在 user 段也压不过 system 段的输出契约——把两者拼成一坨，
 * 模型对「谁是规则、谁是素材」就没有分层了。
 *
 * <p><b>预算先定，再谈提示词。</b> {@code resume_text} 入库上限 8000 字，
 * 但提示词里只放 2000 字：7B 每多 1000 字输入，首字大约多 0.3~0.5s，
 * 8000 字全塞进去，出题会从 3s 掉到 6s，A15 的 5s 首字直接破。
 */
@Component
public class InterviewPromptBuilder {

    /** 裁剪标记：中间被省略的部分 */
    private static final String OMIT = "……（中间省略）……";

    private final InterviewProperties props;
    private final InterviewJson json;

    public InterviewPromptBuilder(InterviewProperties props, InterviewJson json) {
        this.props = props;
        this.json = json;
    }

    // ------------------------------------------------------------------
    // 出题 + rubric（一次调用同源产出）
    // ------------------------------------------------------------------

    /**
     * 出题用的 system 提示词：只讲身份、输出契约与硬约束，不含任何业务数据。
     *
     * @return system 文本
     */
    public String questionSystem() {
        return "你是「渡口 Ferry」的模拟面试官，负责向候选人提一个可被评估的面试题，"
                + "并同时给出这道题的考察点。\n\n"
                + "【输出】\n"
                + "只输出一个 JSON 对象，不要 markdown 代码块，不要任何解释文字，不要前后缀：\n"
                + "{\"question\":\"题干\",\"points\":[{\"code\":\"lower_snake\",\"point\":\"可判定的考察点\",\"weight\":0.35}]}\n\n"
                + "【硬约束】\n"
                + "1. points 必须 3 或 4 个，weight 之和必须等于 1.0（建议 0.4/0.3/0.3）。\n"
                + "2. question 60~200 字，只问一个问题；不要出现“以下”“上面”“第几点”这类指代；"
                + "不要一次列多个子问题。\n"
                + "3. point 写成“能说出…/能给出…/能比较…/能举出…”这种可以被回答命中的句子，8~30 字；"
                + "禁止使用“了解/熟悉/掌握/具备良好的”这类无法判定的词。\n"
                + "4. code 用 lower_snake_case，不超过 24 字符，同一题内不重复。\n"
                + "5. 不要给出答案，不要给出评分说明。";
    }

    /**
     * 出题用的 user 提示词：岗位元信息 + JD + 简历 + 已完成轮次 + 本轮任务。
     *
     * @param ctx 出题上下文
     * @return user 文本
     */
    public String questionUser(QuestionContext ctx) {
        String jd = budgetJd(ctx.getJd());
        String resume = budgetResume(ctx.getResumeText());
        String history = answeredSummary(ctx.getAnsweredTurns());

        String body = composeQuestion(ctx, jd, resume, history);
        int budget = props.getMaxPromptChars();
        // 超预算时的丢弃顺序：已完成轮次 -> 简历尾 -> JD 尾（越靠后的信息越不可省）
        if (body.length() > budget && !history.isEmpty()) {
            history = "";
            body = composeQuestion(ctx, jd, resume, history);
        }
        if (body.length() > budget && !resume.isEmpty()) {
            resume = trimMiddle(resume, Math.max(200, resume.length() / 2), 60);
            body = composeQuestion(ctx, jd, resume, history);
        }
        if (body.length() > budget && !jd.isEmpty()) {
            jd = trimMiddle(jd, Math.max(400, jd.length() / 2), 70);
            body = composeQuestion(ctx, jd, resume, history);
        }
        return body;
    }

    /**
     * 拼装出题 user 段。
     *
     * @param ctx     上下文
     * @param jd      JD（已裁剪）
     * @param resume  简历（已裁剪）
     * @param history 已完成轮次摘要
     * @return user 文本
     */
    private String composeQuestion(QuestionContext ctx, String jd, String resume, String history) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("你是「渡口 Ferry」的模拟面试官，正在面试一位应聘【")
                .append(nullTo(ctx.getJobName(), "该岗位")).append("】岗位的候选人。\n")
                .append("岗位信息：")
                .append(nullTo(ctx.getCity(), "-")).append(" / ")
                .append(nullTo(ctx.getEducation(), "-")).append(" / ")
                .append(nullTo(ctx.getExperience(), "-")).append(" / ")
                .append(nullTo(ctx.getJobCategory(), "-")).append("\n\n");

        sb.append("【岗位描述】\n").append(jd.isEmpty() ? "（岗位描述为空，请按岗位名与类别提一个通用但具体的题）" : jd)
                .append("\n\n");

        sb.append("【候选人简历（节选）】\n");
        if (resume.isEmpty()) {
            sb.append("（候选人未提供简历，请按岗位要求提问）\n");
        } else {
            sb.append(resume).append('\n');
        }
        sb.append('\n');

        if (history != null && !history.isEmpty()) {
            sb.append("【已完成的轮次】\n").append(history).append("\n\n");
        }

        sb.append("【本轮任务】\n")
                .append("这是第 ").append(ctx.getSeq()).append(" 题，考察主题：")
                .append(ctx.getTopic() == null ? "技术基础" : ctx.getTopic().getLabel())
                .append("。").append(topicInstruction(ctx.getTopic())).append('\n');

        if (ctx.isFollowup()) {
            sb.append('\n').append(followupBlock(ctx));
        }
        return sb.toString();
    }

    /**
     * 追问段：把上一题与上一答原样给模型，并要求只针对回答里出现过的具体词发问。
     *
     * @param ctx 上下文
     * @return 追问说明
     */
    private String followupBlock(QuestionContext ctx) {
        String reason = "too_short".equals(ctx.getFollowupReason())
                ? "回答少于 " + props.getMinAnswerChars() + " 字"
                : "核心考察点未答到";
        String answer = ctx.getParentAnswer() == null ? "" : ctx.getParentAnswer().trim();
        if (answer.length() > props.getMaxAnswerChars()) {
            answer = answer.substring(0, props.getMaxAnswerChars());
        }
        return "【这是对上一题的追问】\n"
                + "上一题：" + nullTo(ctx.getParentQuestion(), "-") + "\n"
                + "候选人的回答：" + answer + "\n"
                + "追问原因：" + reason + "\n\n"
                + "要求：\n"
                + "- 只问一件事，必须指向回答里出现过的具体词（技术名、项目名、数字），"
                + "不要问“还有其他吗”这种空问题；\n"
                + "- 不要重复上一题；\n"
                + "- 60~120 字；\n"
                + "- 仍然要给出 3~4 个考察点，围绕这次追问想确认的内容。\n";
    }

    /**
     * 主题位对应的出题指令（「题对得上岗位」的具体落点）。
     *
     * @param topic 主题位
     * @return 指令文本
     */
    private String topicInstruction(InterviewTopic topic) {
        if (topic == null) {
            return "从 JD 要求的技术里挑一个，问原理或排障，不要问八股定义的背诵";
        }
        switch (topic) {
            case SELF_INTRO:
                return "让候选人做自我介绍，要求结合与本岗位最相关的经历，不要问泛泛的“介绍一下自己”";
            case PROJECT:
                return "从简历里挑一个最相关的项目追问细节；简历为空时按 JD 里的核心技术栈假设一个典型项目场景";
            case TECH:
                return "从 JD 要求的技术里挑一个，问原理或排障，不要问八股定义的背诵";
            case MATCH:
                return "结合 JD 的职责与城市/经验要求，问候选人为什么匹配、哪些经历能迁移";
            case ASK_BACK:
                return "固定题干，不走模型";
            default:
                return "按岗位要求提一个具体的问题";
        }
    }

    // ------------------------------------------------------------------
    // 评分（逐点核验）
    // ------------------------------------------------------------------

    /**
     * 评分 system 提示词。
     *
     * <p>这里的硬约束都是从实测故障反推出来的：
     * <ul>
     *   <li>只给一条 verdict 示例时，模型就只回一条，其余点全按 miss 算，
     *       好答案被打 40 分——所以必须写死「verdicts 恰好 N 条、code 一一对应」；</li>
     *   <li>{@code missing} 不再让模型复述：服务端用 verdicts 推导，模型多写一遍只会挤出
     *   {@code max_tokens}，导致 JSON 被截断；</li>
     *   <li>evidence 收到 5~30 字：太长模型会拼接两句不相邻的话，子串校验必然失败。</li>
     * </ul>
     *
     * @return system 文本
     */
    public String gradingSystem() {
        return "你是面试评分员。只依据候选人这段回答做判断，不得使用回答以外的信息，"
                + "也不得猜测他没说过的内容。\n\n"
                + "【输出】\n"
                + "只输出一个 JSON 对象，不要代码块，不要解释，不要任何前后缀：\n"
                + "{\"verdicts\":[{\"code\":\"考察点里的code\",\"verdict\":\"hit|partial|miss\","
                + "\"evidence\":\"逐字摘自回答的片段或null\"}],\n"
                + " \"structure\":{\"score\":0,\"evidence\":\"...\"},\n"
                + " \"match\":{\"score\":0,\"evidence\":\"...\"},\n"
                + " \"advice\":[\"一条≤30字的建议\"]}\n\n"
                + "【硬约束】\n"
                + "1. verdicts 必须恰好 N 条（N = 上面【考察点】的条目数），code 必须与考察点一一对应。"
                + "漏任何一个 code、或多出考察点以外的 code，都算无效输出。不要只写一条。\n"
                + "2. evidence 必须从回答里逐字复制，5~30 字，不得改写、不得拼接两处不相邻的话；"
                + "找不到能支撑的原文就填 null，同时该条 verdict 必须是 miss。\n"
                + "3. advice 只写 1 条，≤30 字，写成「下次回答时先说…再补…」，不要写「加强练习/多准备」。\n"
                + "4. structure / match 各给 0~100 的整数分，并各附一句 evidence。\n"
                + "5. 不要输出 missing 字段（未命中的考察点由服务端根据 verdicts 推导）。\n"
                + "6. 判定标准：hit=明确说到且能指到具体句子；partial=方向对但缺关键要素"
                + "（比如只说了一种防护手段，而点是「至少两种」）；miss=没提到或说错。拿不准就判 miss。\n"
                + "7. structure 看「结论先行 / 分点表达 / 收束」三条；match 看是否用上 JD 里的词、"
                + "是否落到这个岗位的真实场景。";
    }

    /**
     * 评分 user 提示词：题目 + 考察点（含权重，供模型理解重要性）+ 回答 + JD。
     *
     * <p>JD 是给 {@code match} 维度用的：PRD 要求「岗位匹配度看是否用上了 JD 里的词」，
     * 不给 JD 这项只能靠猜。它只影响 match 分，不影响逐点判定。
     *
     * @param turn   轮次（取题干与 rubric）
     * @param answer 回答原文
     * @param jd     岗位描述
     * @return user 文本
     */
    public String gradingUser(AiInterviewTurn turn, String answer, String jd) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("【题目】\n").append(nullTo(turn.getQuestion(), "-")).append("\n\n");
        List<RubricPoint> points = parseRubric(turn.getRubric());
        // 明确写出条数：模型对「N 条」的服从度明显高于「覆盖全部 code」
        sb.append("【考察点】（共 ").append(points.size()).append(" 条，verdicts 必须恰好 ")
                .append(points.size()).append(" 条）\n");
        if (points.isEmpty()) {
            sb.append("（无）\n");
        } else {
            for (int i = 0; i < points.size(); i++) {
                RubricPoint p = points.get(i);
                sb.append(i + 1).append(". [").append(p.getCode()).append("] ")
                        .append(p.getPoint())
                        .append("（权重 ").append(p.getWeight() == null ? "0" : p.getWeight().toPlainString())
                        .append("）\n");
            }
        }
        sb.append('\n');
        String jdText = budgetJd(jd);
        if (!jdText.isEmpty()) {
            sb.append("【岗位描述（仅用于判断 match 维度，不得据此补充回答内容）】\n")
                    .append(jdText).append("\n\n");
        }
        String safeAnswer = answer == null ? "" : answer.trim();
        if (safeAnswer.length() > props.getMaxAnswerChars()) {
            safeAnswer = safeAnswer.substring(0, props.getMaxAnswerChars());
        }
        sb.append("【候选人回答】\n\"\"\"\n").append(safeAnswer).append("\n\"\"\"\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 反问
    // ------------------------------------------------------------------

    /**
     * 反问轮 system 提示词。
     *
     * @param companyName 公司名
     * @return system 文本
     */
    public String askBackSystem(String companyName) {
        return "你是【" + nullTo(companyName, "这家公司") + "】的面试官。候选人问了你一个问题，"
                + "请依据岗位描述回答。\n\n"
                + "【规则】\n"
                + "1. 只能使用岗位描述里出现的信息。描述里没写的（团队规模、薪资、加班、融资、汇报线），"
                + "直接说「这一点岗位描述里没有写，建议在面试中直接问招聘方」，不要用行业常识补充。\n"
                + "2. 150 字以内，用中文，语气平实，不要客套。\n"
                + "3. 不要反问候选人，不要给建议，只回答这个问题。\n"
                + "4. 只输出回答正文，不要加“回答：”这样的前缀，不要用 Markdown。";
    }

    /**
     * 反问轮 user 提示词。
     *
     * @param question 候选人提的问题
     * @param jd       岗位描述
     * @return user 文本
     */
    public String askBackUser(String question, String jd) {
        String jdText = budgetJd(jd);
        return "【岗位描述】\n"
                + (jdText.isEmpty() ? "（岗位描述为空）" : jdText)
                + "\n\n【候选人的问题】\n"
                + nullTo(question, "")
                + "\n\n请按规则回答。";
    }

    // ------------------------------------------------------------------
    // 预算与工具
    // ------------------------------------------------------------------

    /**
     * JD 预算：头 80% + 省略标记 + 尾 20%（尾部常含任职要求，不能丢）。
     *
     * @param jd 原文
     * @return 裁剪后的文本
     */
    private String budgetJd(String jd) {
        return trimMiddle(jd, props.getMaxJdChars(), 80);
    }

    /**
     * 简历预算：头 70% + 省略标记 + 尾 30%（尾部常含教育/联系方式）。
     *
     * @param resume 原文
     * @return 裁剪后的文本
     */
    private String budgetResume(String resume) {
        return trimMiddle(resume, props.getMaxResumePromptChars(), 70);
    }

    /**
     * 已答轮次摘要：最近 N 个已答<b>主问题</b>，每条 {@code 第N题（主题）：前200字}。
     *
     * <p>只取主问题：追问本身已经是对主问题的补充，再列出来会让模型以为问过两遍。
     *
     * @param answered 已答轮次（升序）
     * @return 摘要文本，没有则为空串
     */
    private String answeredSummary(List<AiInterviewTurn> answered) {
        if (answered == null || answered.isEmpty()) {
            return "";
        }
        int limit = Math.max(0, props.getHistoryTurns());
        if (limit == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(512);
        int taken = 0;
        for (int i = answered.size() - 1; i >= 0 && taken < limit; i--) {
            AiInterviewTurn t = answered.get(i);
            if (t == null || t.getParentSeq() != null || t.getAnswer() == null) {
                continue;
            }
            String answer = t.getAnswer().replaceAll("\\s+", " ").trim();
            if (answer.length() > props.getHistoryAnswerChars()) {
                answer = answer.substring(0, props.getHistoryAnswerChars());
            }
            sb.insert(0, "第" + t.getSeq() + "题（" + InterviewTopic.labelOf(t.getTopic()) + "）：" + answer + "\n");
            taken++;
        }
        return sb.toString().trim();
    }

    /**
     * 中间裁剪：保留头部与原尾部，中间放省略标记。
     *
     * @param text        原文
     * @param limit       字符上限
     * @param headPercent 头部占比（0~100）
     * @return 裁剪后的文本
     */
    private String trimMiddle(String text, int limit, int headPercent) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.isEmpty() || t.length() <= limit) {
            return t;
        }
        int head = Math.max(1, limit * headPercent / 100);
        int tail = Math.max(0, limit - head - OMIT.length());
        if (tail == 0) {
            return t.substring(0, Math.min(t.length(), limit));
        }
        return t.substring(0, head) + OMIT + t.substring(t.length() - tail);
    }

    /**
     * 解析轮次里的 rubric；解析失败返回空列表（评分会因此降级，不会崩）。
     *
     * @param rubricJson rubric JSON
     * @return 考察点
     */
    private List<RubricPoint> parseRubric(String rubricJson) {
        return RubricPoint.parse(json, rubricJson);
    }

    private static String nullTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
