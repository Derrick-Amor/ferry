package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 按 interviewId 的进程内互斥：同一场面试同时只允许一个出题请求。
 *
 * <p>为什么要锁：{@code POST /question} 是「读当前轮次 → 调模型（3~6s）→ 落库」的长事务，
 * 两个标签页同时点「开始」会各插一条未答轮次，用户回来就不知道该答哪一条。
 * 加锁后第二个请求直接 400「有一道题尚未作答，请先回答」——排队让它等 6s 再失败，体验更差。
 *
 * <p><b>已知边界</b>（写进 HANDOFF）：这是 JVM 内锁，多副本部署会失效。
 * 那时的最后一道闸是数据库的 {@code uk_turn_interview_seq} 唯一键，
 * 真正的解法是换成 Redis 的 {@code SET NX PX}。当前 compose 只有 1 个 backend 副本，够用。
 */
@Service
public class InterviewLockRegistry {

    private static final Logger log = LoggerFactory.getLogger(InterviewLockRegistry.class);

    private final ConcurrentHashMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    /**
     * 尝试加锁，不等待。
     *
     * @param interviewId 面试ID
     * @return true 表示拿到锁
     */
    public boolean tryLock(Long interviewId) {
        if (interviewId == null) {
            return false;
        }
        ReentrantLock lock = locks.computeIfAbsent(interviewId, k -> new ReentrantLock());
        boolean locked = lock.tryLock();
        if (!locked) {
            log.info("[interview] 出题锁被占用 id={}", interviewId);
        }
        return locked;
    }

    /**
     * 释放锁。只应由拿到锁的那次调用释放。
     *
     * @param interviewId 面试ID
     */
    public void unlock(Long interviewId) {
        if (interviewId == null) {
            return;
        }
        ReentrantLock lock = locks.get(interviewId);
        if (lock == null) {
            return;
        }
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }
}
