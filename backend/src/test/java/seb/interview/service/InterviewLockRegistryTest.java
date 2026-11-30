package seb.interview.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 分布式锁的单测。
 *
 * <p>重点不是「能不能加锁」，而是几个容易写错的地方：
 * <ul>
 *   <li>加锁必须带 TTL（{@code NX} 不带 {@code PX} 会留死锁，进程崩溃后永远没人能拿）；</li>
 *   <li>释放必须带 token（否则会删掉别人的锁）；</li>
 *   <li>Redis 挂掉要降级，且降级后仍然是严格互斥（同线程也不能重入）。</li>
 * </ul>
 */
class InterviewLockRegistryTest {

    private static final Long ID = 42L;

    private StringRedisTemplate redis;

    private ValueOperations<String, String> ops;

    private InterviewLockRegistry registry;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        registry = new InterviewLockRegistry(redis, 30);
    }

    @Test
    @DisplayName("加锁：写 ferry:interview:lock:{id}，带 30s TTL，返回持有者标识")
    void acquireWritesKeyWithTtl() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        String token = registry.tryLock(ID);

        assertThat(token).isNotBlank();
        verify(ops).setIfAbsent(eq("ferry:interview:lock:42"), eq(token), eq(Duration.ofSeconds(30)));
    }

    @Test
    @DisplayName("锁已被占：返回 null，这是调用方回 400 的依据")
    void acquireWhenHeld() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertThat(registry.tryLock(ID)).isNull();
    }

    @Test
    @DisplayName("释放：走 Lua 比对后删除，而不是裸 DEL")
    void releaseUsesScript() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L);

        registry.unlock(ID, "token-1");

        verify(redis).execute(any(RedisScript.class),
                eq(List.of("ferry:interview:lock:42")), eq("token-1"));
    }

    @Test
    @DisplayName("没拿到锁（token 为 null）时释放是空操作")
    void releaseWithoutToken() {
        registry.unlock(ID, null);

        verify(redis, never()).execute(any(RedisScript.class), anyList(), any());
    }

    @Test
    @DisplayName("Redis 异常降级：仍然互斥，同线程第二次也拿不到")
    void fallbackToLocalLock() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        String first = registry.tryLock(ID);
        assertThat(first).isNotBlank();

        // 同线程再申请也必须失败：这里用的是信号量而不是可重入锁
        assertThat(registry.tryLock(ID)).isNull();

        registry.unlock(ID, first);
        assertThat(registry.tryLock(ID)).isNotBlank();
    }

    @Test
    @DisplayName("降级时用别人的 token 释放无效")
    void fallbackRejectsForeignToken() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        String token = registry.tryLock(ID);
        registry.unlock(ID, "someone-else");

        // 仍然占着：上一步没有真的释放
        assertThat(registry.tryLock(ID)).isNull();
        registry.unlock(ID, token);
        assertThat(registry.tryLock(ID)).isNotBlank();
    }
}
