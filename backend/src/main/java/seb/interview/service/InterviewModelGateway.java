package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import seb.interview.config.InterviewProperties;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 面试链路唯一和模型打交道的地方。
 *
 * <p><b>为什么用 {@code stream} 聚合而不是 {@code call}。</b> 出题要的是「拿到完整 JSON」，
 * 但我们需要一个能真正取消上游的截止时间：{@code Flux.timeout(d)} 超时会 cancel 上游订阅，
 * WebClient 随之关闭连接，模型侧真的停止生成——这比给 {@code Future} 设超时可靠
 * （后者断不掉 HTTP 请求，token 照样烧）。
 *
 * <p><b>失败一律返回 null，不抛异常。</b> 调用方（出题 / 评分 / 反问）都有各自的降级路径，
 * 抛异常只会让三层各写一个 try-catch。日志里只打
 * {@code code/model/elapsed/reason}，<b>不打 prompt</b>——prompt 里有简历与回答原文。
 */
@Service
public class InterviewModelGateway {

    private static final Logger log = LoggerFactory.getLogger(InterviewModelGateway.class);

    /** 失败代码：超时（可切备用题 / 可重试） */
    public static final String CODE_TIMEOUT = "MODEL_TIMEOUT";
    /** 失败代码：模型不可用（网络 / 鉴权 / 5xx） */
    public static final String CODE_UNAVAILABLE = "MODEL_UNAVAILABLE";

    /** block 比 Flux 的 timeout 多留 800ms，避免「内层刚超时就报 blocking timeout」的假象 */
    private static final long BLOCK_MARGIN_MS = 800L;

    private final ChatClient chatClient;
    private final InterviewProperties props;

    public InterviewModelGateway(@Qualifier("interviewChatClient") ChatClient chatClient,
                                 InterviewProperties props) {
        this.chatClient = chatClient;
        this.props = props;
    }

    /**
     * 出题 / 追问：走 {@code chat-model}。
     *
     * @param system      系统提示词
     * @param user        用户提示词（含 JD、简历、上下文）
     * @param temperature 温度
     * @param maxTokens   输出上限
     * @param timeoutMs   超时
     * @return 模型原始输出；超时 / 异常 / 空输出均为 null
     */
    public String callJson(String system, String user, double temperature, int maxTokens, long timeoutMs) {
        return invoke(props.getChatModel(), system, user, temperature, maxTokens, timeoutMs);
    }

    /**
     * 评分：走 {@code grade-model}，温度与上限取评分专用配置。
     *
     * <p>独立一个方法而不是让调用方传模型名，是为了「换评分模型只改一行配置」——
     * 模型名一旦成为调用方参数，早晚会有第二处传错。
     *
     * <p>返回 {@link Reply} 而不是裸 String：评分超时要区分「超时」与「不可用」，
     * 因为两者在业务上处置不同（前者等报告阶段补评，后者多半是 Key/网络问题），
     * 日志里也必须能看出是哪一种。
     *
     * @param system    系统提示词
     * @param user      用户提示词
     * @param timeoutMs 本次调用的超时（answer 6s / 报告补评 12s）
     * @return 模型原始输出或失败代码
     */
    public Reply callGrade(String system, String user, long timeoutMs) {
        return invokeReply(props.getGradeModel(), system, user,
                props.getGradeTemperature(), props.getGradeMaxTokens(), timeoutMs);
    }

    /**
     * 反问轮：模型回的是散文而不是 JSON，因此单独留一个入口语义更清楚。
     *
     * @param system      系统提示词
     * @param user        用户提示词
     * @param temperature 温度
     * @param maxTokens   输出上限
     * @param timeoutMs   超时
     * @return 纯文本回答；失败为 null
     */
    public String callText(String system, String user, double temperature, int maxTokens, long timeoutMs) {
        return invoke(props.getChatModel(), system, user, temperature, maxTokens, timeoutMs);
    }

    /**
     * 统一的调用实现。
     *
     * @param model       模型名
     * @param system      系统提示词
     * @param user        用户提示词
     * @param temperature 温度
     * @param maxTokens   输出上限
     * @param timeoutMs   超时
     * @return 文本；失败为 null
     */
    private String invoke(String model, String system, String user,
                          double temperature, int maxTokens, long timeoutMs) {
        return invokeReply(model, system, user, temperature, maxTokens, timeoutMs).text();
    }

    /**
     * 统一的调用实现（带失败代码）。
     *
     * @param model       模型名
     * @param system      系统提示词
     * @param user        用户提示词
     * @param temperature 温度
     * @param maxTokens   输出上限
     * @param timeoutMs   超时
     * @return 文本或失败代码，二者必有其一
     */
    private Reply invokeReply(String model, String system, String user,
                              double temperature, int maxTokens, long timeoutMs) {
        long start = System.currentTimeMillis();
        StringBuilder buffer = new StringBuilder(1024);
        AtomicBoolean timeout = new AtomicBoolean(false);
        try {
            ChatOptions options = ChatOptions.builder()
                    .model(model)
                    .temperature(temperature)
                    .maxTokens(maxTokens)
                    .build();
            // 刻意用 messages(...) 而不是 system()/user()：后两者会把文本当 StringTemplate 渲染，
            // 而我们的提示词里全是 JSON 的 {}（如 {"question":...}），会被当成占位符直接抛异常。
            // 直接构造 Message 就是「原样发送」，不需要为花括号写转义。
            Flux<String> flux = chatClient.prompt()
                    .messages(new SystemMessage(system), new UserMessage(user))
                    .options(options)
                    .stream()
                    .content();
            flux.timeout(Duration.ofMillis(timeoutMs))
                    .doOnError(e -> timeout.set(isTimeout(e)))
                    .doOnNext(buffer::append)
                    .blockLast(Duration.ofMillis(timeoutMs + BLOCK_MARGIN_MS));
            String text = buffer.toString();
            if (text.isBlank()) {
                String code = timeout.get() ? CODE_TIMEOUT : CODE_UNAVAILABLE;
                log.warn("[interview] 模型返回空输出 code={} model={} elapsed={}ms",
                        code, model, System.currentTimeMillis() - start);
                return new Reply(null, code);
            }
            log.info("[interview] 模型调用完成 model={} elapsed={}ms chars={}",
                    model, System.currentTimeMillis() - start, text.length());
            return new Reply(text, null);
        } catch (Exception e) {
            String code = isTimeout(e) ? CODE_TIMEOUT : CODE_UNAVAILABLE;
            log.warn("[interview] 模型调用失败 code={} model={} elapsed={}ms reason={}",
                    code, model, System.currentTimeMillis() - start, e.getClass().getSimpleName());
            return new Reply(null, code);
        }
    }

    /**
     * 一次模型调用的结果：成功时 {@code text} 非空、{@code failureCode} 为 null；
     * 失败时相反。用 record 是为了让调用方无法忽略失败代码（裸 null 只能看出「失败了」）。
     *
     * @param text        模型输出
     * @param failureCode {@link #CODE_TIMEOUT} / {@link #CODE_UNAVAILABLE} / null
     */
    public record Reply(String text, String failureCode) {

        /**
         * 是否成功。
         *
         * @return true 表示有文本
         */
        public boolean ok() {
            return text != null && !text.isBlank();
        }
    }

    private boolean isTimeout(Throwable e) {
        Throwable t = e;
        int depth = 0;
        while (t != null && depth < 6) {
            if (t instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            String name = t.getClass().getSimpleName();
            if (name.contains("Timeout")) {
                return true;
            }
            String msg = t.getMessage();
            if (msg != null && msg.toLowerCase().contains("timeout")) {
                return true;
            }
            t = t.getCause();
            depth++;
        }
        return false;
    }
}
