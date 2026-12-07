package seb.common.sms;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 本地开发用的短信通道：把验证码写进服务端日志。
 *
 * <p>为什么不是「假装发送成功、验证码永远是 123456」：那等于把一个可预测的
 * 万能码写进代码，安全性比原来的漏洞还差。写日志至少保持了「验证码由服务端
 * 随机生成、一次性、5 分钟过期」这些真实属性，只是投递方式换成了日志。
 *
 * <p>演示时这样取码：
 * <pre>
 * docker compose logs backend | grep '[sms]'
 * </pre>
 *
 * <p><b>上线前必须替换</b>：日志能被任何有容器权限的人读到。替换方式是提供另一个
 * {@link SmsSender} 实现并让这个 Bean 失效（例如加 {@code @Profile("dev")}）。
 */
@Component
public class LoggingSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingSmsSender.class);

    @Override
    public void send(String phone, String code) {
        // 手机号脱敏：日志里不落完整号码
        String masked = phone == null || phone.length() < 11
                ? "***"
                : phone.substring(0, 3) + "****" + phone.substring(7);
        log.warn("[sms] 未配置短信服务商，验证码走日志：phone={} code={}", masked, code);
    }
}
