package seb.interview.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 面试链路的 {@link ChatClient}。
 *
 * <p>单独起一个 Bean（名字 {@code interviewChatClient}）而不是复用默认的
 * {@code ChatClient.Builder}，是为了让「面试要调模型」这件事在依赖图上可见：
 * 以后要给面试单独配重试、 advisors 或另一个 base-url，只改这个 Bean 的构建过程，
 * 不会顺带影响助教链路（A18 要求助教 10/10、5/5、6/6 一个都不掉）。
 *
 * <p>温度、max_tokens、模型名都不在这里定：它们在每次请求的
 * {@code ChatOptions} 上，由 {@code InterviewModelGateway} 按调用场景传入——
 * 出题要 0.2 的多样性，评分要 0.0 的可复现，两者共用一个 Bean 也不会串。
 */
@Configuration
public class InterviewChatClientConfig {

    /**
     * 面试专用 ChatClient。
     *
     * @param builder Spring AI 自动装配的构造器
     * @return ChatClient 实例
     */
    @Bean("interviewChatClient")
    public ChatClient interviewChatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
