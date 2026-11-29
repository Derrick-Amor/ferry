package seb.service;

import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import seb.common.BusinessException;
import seb.common.sms.SmsSender;

import java.security.SecureRandom;
import java.time.Duration;

/**
 * 短信验证码：签发、校验、一次性消费。
 *
 * <p>存在 Redis 而不是 MySQL：验证码是「5 分钟内有效、用过即废」的短命数据，
 * 用 TTL 表达过期比在表里加 `expire_at` 再定时清理干净得多；而且它天然是
 * key-value，不需要事务。
 *
 * <p>三条防线，缺一条这个功能就只是「加了个字段」：
 * <ol>
 *   <li><b>一次性</b>：校验通过立刻删除，重放同一个码无效；</li>
 *   <li><b>限频</b>：同一手机号 60 秒内只能发一次，挡住短信轰炸与撞码；</li>
 *   <li><b>限次</b>：同一个码最多试 5 次，超了就作废，挡住 6 位数字的暴力枚举。</li>
 * </ol>
 *
 * <p>Redis 不可用时不降级：直接抛错。缓存挂了可以回源，验证码挂了不能放行——
 * 这是安全组件与加速组件的本质区别。
 */
@Service
public class VerificationCodeService {

    private static final Logger log = LoggerFactory.getLogger(VerificationCodeService.class);

    /** 验证码本身：ferry:pwd-code:13900000001 */
    private static final String CODE_KEY = "ferry:pwd-code:";

    /** 发送冷却：ferry:pwd-code:cd:13900000001 */
    private static final String COOLDOWN_KEY = "ferry:pwd-code:cd:";

    /** 错误次数：ferry:pwd-code:try:13900000001 */
    private static final String ATTEMPT_KEY = "ferry:pwd-code:try:";

    private static final Duration CODE_TTL = Duration.ofMinutes(5);

    private static final Duration COOLDOWN_TTL = Duration.ofSeconds(60);

    private static final int MAX_ATTEMPTS = 5;

    private static final SecureRandom RANDOM = new SecureRandom();

    @Resource
    private StringRedisTemplate redis;

    @Resource
    private SmsSender smsSender;

    /**
     * 签发并发送验证码。
     *
     * @param phone 手机号
     */
    public void send(String phone) {
        Boolean acquired = redis.opsForValue()
                .setIfAbsent(COOLDOWN_KEY + phone, "1", COOLDOWN_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            throw new BusinessException("验证码已发送，请 60 秒后再试");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        redis.opsForValue().set(CODE_KEY + phone, code, CODE_TTL);
        redis.delete(ATTEMPT_KEY + phone);

        try {
            smsSender.send(phone, code);
        } catch (RuntimeException e) {
            // 没发出去就别把码留在 Redis 里，也别让用户白等 60 秒冷却
            redis.delete(CODE_KEY + phone);
            redis.delete(COOLDOWN_KEY + phone);
            log.error("[pwd-code] 验证码发送失败，已回滚 phone={}", mask(phone), e);
            throw new BusinessException("验证码发送失败，请稍后重试");
        }
    }

    /**
     * 校验并消费验证码。通过后该码立即失效。
     *
     * @param phone 手机号
     * @param code  用户输入的验证码
     */
    public void verifyAndConsume(String phone, String code) {
        String saved = redis.opsForValue().get(CODE_KEY + phone);
        if (saved == null) {
            throw new BusinessException("验证码已过期，请重新获取");
        }

        Long attempts = redis.opsForValue().increment(ATTEMPT_KEY + phone);
        if (attempts != null && attempts == 1L) {
            redis.expire(ATTEMPT_KEY + phone, CODE_TTL);
        }
        if (attempts != null && attempts > MAX_ATTEMPTS) {
            redis.delete(CODE_KEY + phone);
            redis.delete(ATTEMPT_KEY + phone);
            throw new BusinessException("验证码错误次数过多，请重新获取");
        }

        if (!saved.equals(code)) {
            throw new BusinessException("验证码错误");
        }

        // 一次性：删掉之后，同一个码再提交就是「已过期」
        redis.delete(CODE_KEY + phone);
        redis.delete(ATTEMPT_KEY + phone);
    }

    private static String mask(String phone) {
        return phone == null || phone.length() < 11
                ? "***"
                : phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
