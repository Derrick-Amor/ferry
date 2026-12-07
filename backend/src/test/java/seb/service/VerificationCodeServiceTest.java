package seb.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.BusinessException;
import seb.common.sms.SmsSender;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 短信验证码的单测。
 *
 * <p>这是安全组件，测试重点不是「能不能发出码」，而是三条防线是否真的生效：
 * 一次性、限频、限次。少一条，6 位数字就等于没有。
 */
class VerificationCodeServiceTest {

    private static final String PHONE = "13900000001";

    private StringRedisTemplate redis;

    private ValueOperations<String, String> ops;

    private SmsSender smsSender;

    private VerificationCodeService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        smsSender = mock(SmsSender.class);
        when(redis.opsForValue()).thenReturn(ops);

        service = new VerificationCodeService();
        ReflectionTestUtils.setField(service, "redis", redis);
        ReflectionTestUtils.setField(service, "smsSender", smsSender);
    }

    @Test
    @DisplayName("签发：6 位数字、5 分钟有效、交给短信通道")
    void sendIssuesSixDigitCode() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        service.send(PHONE);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(smsSender).send(eq(PHONE), code.capture());
        assertThat(code.getValue()).matches("^[0-9]{6}$");
        verify(ops).set(eq("ferry:pwd-code:" + PHONE), eq(code.getValue()), eq(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("限频：60 秒内重复申请被拒，且不会重发短信")
    void rejectsWithinCooldown() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertThatThrownBy(() -> service.send(PHONE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("60 秒");

        verify(smsSender, never()).send(anyString(), anyString());
    }

    @Test
    @DisplayName("发送失败要回滚验证码与冷却，不让用户白等 60 秒")
    void rollsBackWhenSmsFails() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        org.mockito.Mockito.doThrow(new RuntimeException("gateway down"))
                .when(smsSender).send(anyString(), anyString());

        assertThatThrownBy(() -> service.send(PHONE)).isInstanceOf(BusinessException.class);

        verify(redis).delete("ferry:pwd-code:" + PHONE);
        verify(redis).delete("ferry:pwd-code:cd:" + PHONE);
    }

    @Test
    @DisplayName("一次性：校验通过后立刻删除，同一个码不能重放")
    void codeIsOneTime() {
        when(ops.get("ferry:pwd-code:" + PHONE)).thenReturn("123456");
        when(ops.increment("ferry:pwd-code:try:" + PHONE)).thenReturn(1L);

        service.verifyAndConsume(PHONE, "123456");

        verify(redis).delete("ferry:pwd-code:" + PHONE);
    }

    @Test
    @DisplayName("码错不删码，允许用户再试")
    void wrongCodeKeepsCode() {
        when(ops.get("ferry:pwd-code:" + PHONE)).thenReturn("123456");
        when(ops.increment("ferry:pwd-code:try:" + PHONE)).thenReturn(1L);

        assertThatThrownBy(() -> service.verifyAndConsume(PHONE, "000000"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("验证码错误");

        verify(redis, never()).delete("ferry:pwd-code:" + PHONE);
    }

    @Test
    @DisplayName("过期或从未签发都按「已过期」处理")
    void expiredCode() {
        when(ops.get("ferry:pwd-code:" + PHONE)).thenReturn(null);

        assertThatThrownBy(() -> service.verifyAndConsume(PHONE, "123456"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已过期");
    }

    @Test
    @DisplayName("限次：第 6 次尝试直接作废，挡住 6 位数字的暴力枚举")
    void locksAfterTooManyAttempts() {
        when(ops.get("ferry:pwd-code:" + PHONE)).thenReturn("123456");
        when(ops.increment("ferry:pwd-code:try:" + PHONE)).thenReturn(6L);

        assertThatThrownBy(() -> service.verifyAndConsume(PHONE, "123456"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("次数过多");

        verify(redis).delete("ferry:pwd-code:" + PHONE);
        verify(redis, times(1)).delete("ferry:pwd-code:try:" + PHONE);
    }
}
