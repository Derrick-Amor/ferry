package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 按 interviewId 的互斥：同一场面试同时只允许一个出题请求。
 *
 * <p>为什么要锁：{@code POST /question} 是「读当前轮次 → 调模型（3~6s）→ 落库」的长事务，
 * 两个标签页同时点「开始」会各插一条未答轮次，用户回来就不知道该答哪一条。
 * 加锁后第二个请求直接 400「有一道题尚未作答，请先回答」——排队让它等 6s 再失败，体验更差。
 *
 * <p><b>实现</b>：Redis {@code SET key token NX PX ttl}。多副本部署时锁必须跨进程，
 * 进程内的 {`ReentrantLock`} 只对当前 JVM 有效，两台机器各锁各的，等于没锁。
 *
 * <p><b>为什么解锁要带 token</b>：不加标识的 {@code DEL} 会误删别人的锁——A 拿到锁后卡住
 * 超过 TTL，锁自动过期，B 拿到新锁；此时 A 恢复并 {@code DEL}，删掉的是 B 的锁。
 * 所以释放必须是「比对值再删」，而且比对与删除要在一次 Lua 里完成，
 * 否则 get 与 del 之间仍可能被抢走。
 *
 * <p><b>Redis 不可用时降级到进程内锁</b>：锁是安全网，不是业务依赖。Redis 抖一下就让整个
 * 出题流程报错，代价比「单副本下退回旧行为」大。降级会打 WARN——它意味着多副本场景下
 * 这一层保护失效，那时靠数据库唯一键 {@code uk_turn_interview_seq} 兜底。
 */
@Service
public class InterviewLockRegistry {

    private static final Logger log = LoggerFactory.getLogger(InterviewLockRegistry.class);

    /** 锁键前缀。带业务前缀便于 scan 观察，也不会和缓存键混在一起 */
    private static final String KEY_PREFIX = "ferry:interview:lock:";

    /**
     * 释放锁：值相等才删。
     *
     * <p>写成脚本是为了原子性——分开执行 get 与 del 会留下「正好在两步之间换了持有者」的窗口。
     */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    /** 锁的存活时间要盖住临界区（读轮次 + 调模型 + 落库），留足余量避免中途过期 */
    private final long ttlSeconds;

    /**
     * 降级用：Redis 不可用时的进程内锁。
     *
     * <p>用 {@link Semaphore} 而不是 {@code ReentrantLock}：后者是可重入的，
     * 同一线程再次 {@code tryLock} 会成功——作为「同一场面试只能有一个出题请求」的
     * 互斥量，这个语义是错的。信号量才是严格的一进一出。
     */
    private final ConcurrentHashMap<Long, Semaphore> localLocks = new ConcurrentHashMap<>();

    /** 降级时的持有者标识，保证「谁加的谁解」 */
    private final ConcurrentHashMap<Long, String> localTokens = new ConcurrentHashMap<>();

    public InterviewLockRegistry(StringRedisTemplate redis,
                                 @Value("${ferry.interview.lock-ttl-seconds:30}") long ttlSeconds) {
        this.redis = redis;
        this.ttlSeconds = ttlSeconds;
    }

    /**
     * 尝试加锁，不等待。
     *
     * @param interviewId 面试ID
     * @return 持有者标识；null 表示没拿到锁
     */
    public String tryLock(Long interviewId) {
        if (interviewId == null) {
            return null;
        }
        String token = UUID.randomUUID().toString();
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(
                    KEY_PREFIX + interviewId, token, Duration.ofSeconds(ttlSeconds));
            if (!Boolean.TRUE.equals(ok)) {
                log.info("[interview] 出题锁被占用 id={}", interviewId);
                return null;
            }
            return token;
        } catch (Exception e) {
            log.warn("[interview] Redis 加锁失败，降级为进程内锁 id={} reason={}",
                    interviewId, e.getClass().getSimpleName());
            return lockLocally(interviewId, token);
        }
    }

    /**
     * 释放锁。只应由拿到锁的那次调用释放。
     *
     * @param interviewId 面试ID
     * @param token       加锁时返回的标识；null 表示本次没拿到锁，直接忽略
     */
    public void unlock(Long interviewId, String token) {
        if (interviewId == null || token == null) {
            return;
        }
        // 先判断这把锁是不是「降级时加的本地锁」。只看 Redis 会在 Redis 恢复后
        // 走进远程分支，本地信号量永远不释放——下一次出题就再也拿不到锁了。
        if (token.equals(localTokens.get(interviewId))) {
            unlockLocally(interviewId, token);
            return;
        }
        try {
            Long released = redis.execute(RELEASE_SCRIPT,
                    Collections.singletonList(KEY_PREFIX + interviewId), token);
            if (released != null && released == 0L) {
                // 锁已因超时被回收、且可能已被别人持有——这时绝不能再删
                log.warn("[interview] 释放锁时发现持有者已变，跳过删除 id={}", interviewId);
            }
        } catch (Exception e) {
            log.warn("[interview] Redis 解锁失败，尝试释放进程内锁 id={} reason={}",
                    interviewId, e.getClass().getSimpleName());
            unlockLocally(interviewId, token);
        }
    }

    private String lockLocally(Long interviewId, String token) {
        Semaphore lock = localLocks.computeIfAbsent(interviewId, k -> new Semaphore(1));
        if (!lock.tryAcquire()) {
            log.info("[interview] 出题锁被占用（本地） id={}", interviewId);
            return null;
        }
        localTokens.put(interviewId, token);
        return token;
    }

    private void unlockLocally(Long interviewId, String token) {
        String owner = localTokens.get(interviewId);
        if (!token.equals(owner)) {
            return;
        }
        localTokens.remove(interviewId);
        Semaphore lock = localLocks.get(interviewId);
        if (lock != null) {
            lock.release();
        }
    }
}
