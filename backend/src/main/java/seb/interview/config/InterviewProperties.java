package seb.interview.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * 模拟面试的全部可调参数（{@code ferry.ai.interview.*}）。
 *
 * <p>集中成一个类而不是散落 {@code @Value}，是因为这些值互相约束：
 * 追问「每主题位 1 次 + 整场 3 次」是两条同时生效的上限，
 * 提示词预算又是「JD + 简历 + 历史 ≤ 总量」的加法关系。
 * 放在一起才能一眼看出改一个会不会顶到另一个。
 *
 * <p>所有字段都有 Java 侧默认值，{@code application.properties} 只是显式写出同一份默认值，
 * 这样即使配置被裁掉也不会有 {@code null} 参与运算。
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "ferry.ai.interview")
public class InterviewProperties {

    /**
     * 评分模型：与出题模型解耦，换评分模型不用动出题。
     *
     * <p>选 GLM-4-9B 而不是 Qwen3-8B：后者默认开思考模式，实测首字 40s 直接顶穿 A15，
     * 且关思考要传 {@code enable_thinking:false}，而 Spring AI 1.0 的 {@code OpenAiChatOptions}
     * 没有 extraBody 通道（已 javap 确认），传不进去。GLM-4-9B 非推理模型，指令遵循够用。
     */
    @NotBlank
    private String gradeModel = "THUDM/GLM-4-9B-0414";

    /** 出题 / 追问 / 反问模型（与评分同款，但保持两个键，便于单独换） */
    @NotBlank
    private String chatModel = "THUDM/GLM-4-9B-0414";

    /** 单题回答上限，超出 400 */
    @Min(100)
    private int maxAnswerChars = 3000;

    /** 简历粘贴上限，超出 400 */
    @Min(500)
    private int maxResumeChars = 8000;

    /** 每个主题位追问上限 */
    @Min(0)
    private int maxFollowupPerTopic = 1;

    /** 整场追问总上限（与 maxFollowupPerTopic 同时生效，先到即停） */
    @Min(0)
    private int maxFollowupTotal = 3;

    /** 整场换题上限 */
    @Min(0)
    private int maxSwap = 1;

    /** 出题 / 追问单次模型调用超时，超时切备用题 */
    @Min(1000)
    private long answerTimeoutMs = 30_000L;

    /** 单题核验超时（answer 阶段），超时置 grade_status=0 延后补评 */
    @Min(1000)
    private long gradeTimeoutMs = 6_000L;

    /** 报告阶段补评超时：比 answer 宽，因为补评在后台跑、不进 P95 */
    @Min(1000)
    private long reportGradeTimeoutMs = 12_000L;

    /** 反问回答生成超时 */
    @Min(1000)
    private long askbackTimeoutMs = 15_000L;

    /** 「回答太短」判定门槛 */
    @Min(0)
    private int minAnswerChars = 80;

    /** 备用题库位置，支持 file:/classpath: 前缀 */
    @NotBlank
    private String fallbackQuestions = "file:./config/interview-fallback-questions.json";

    /** JD 进提示词的上限 */
    @Min(500)
    private int maxJdChars = 3000;

    /** 简历进提示词的上限（入库上限是 maxResumeChars，两者刻意不同） */
    @Min(200)
    private int maxResumePromptChars = 2000;

    /** 已答轮次摘要条数 */
    @Min(0)
    private int historyTurns = 3;

    /** 每条摘要的答案截断字数 */
    @Min(20)
    private int historyAnswerChars = 200;

    /** 提示词总预算，超了继续裁 */
    @Min(1000)
    private int maxPromptChars = 7000;

    /** 出题结果题干长度上限，超出视为不合格 */
    @Min(50)
    private int maxQuestionChars = 300;

    /** 出题 / 追问温度 */
    private Double questionTemperature = 0.2d;

    /** 评分温度：0 是为了让同一个回答两次打分一致 */
    private Double gradeTemperature = 0.0d;

    /** 出题输出上限 */
    @Min(100)
    private int questionMaxTokens = 900;

    /** 评分输出上限：只回逐点判定（不含 missing），500 足够，给大了模型反而爱多写 */
    @Min(100)
    private int gradeMaxTokens = 500;

    /** 打字机每片字数 */
    @Min(1)
    private int streamChunkChars = 12;

    /** 打字机片间隔 */
    @Min(0)
    private long streamChunkIntervalMs = 30L;

    /** 单会话硬上限（含换题作废的轮次），超出 400，防死循环 */
    @Min(5)
    private int maxTurns = 10;
}
