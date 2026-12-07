package seb.ai.service;

import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 岗位同步的定时任务。
 *
 * <p>为什么需要它：{@code job} 表是「岗位咨询」的唯一事实来源，但知识库里的岗位文档
 * 是同步出来的副本。企业上架一条新岗位、改一次薪资，如果不重新同步，助手会继续按
 * 旧记录回答——而它自己并不知道自己过期了。这比答错更危险，因为看起来很有据可查。
 *
 * <p>默认每天凌晨 3 点跑一次。同步本身用 SHA-256 判断内容有没有变，
 * 没变就是空跑（50 条岗位的查询 + 哈希比对，毫秒级）；
 * 只有真有变更时才触发索引重建，不会每天白烧一遍 embedding。
 *
 * <p><b>启动补偿</b>：定时任务有个天生缺陷——容器在 03:00 没跑，那一天就被永久跳过。
 * 开发机上尤其常见（晚上关机、第二天下午才开机）。所以启动时检查上次成功同步距今多久，
 * 超过阈值就补一次。这比「每 N 小时轮询」更省：正常一天只跑一次，只有真错过才补。
 */
@Component
public class JobKnowledgeSyncJob {

    private static final Logger log = LoggerFactory.getLogger(JobKnowledgeSyncJob.class);

    /** 上次成功同步的时间戳（毫秒）。放 Redis 而不是建表：它是运行状态，不是业务数据 */
    private static final String LAST_SYNC_KEY = "ferry:job-sync:last";

    /** 补偿标记保留 7 天：过期说明很久没同步，下次启动必然补偿 */
    private static final Duration LAST_SYNC_TTL = Duration.ofDays(7);

    @Resource
    private JobKnowledgeSyncService jobKnowledgeSyncService;

    @Resource
    private KnowledgeRebuildJob knowledgeRebuildJob;

    @Resource
    private StringRedisTemplate redis;

    /** 是否启用，便于在不需要的环境关掉 */
    @Value("${ferry.ai.job-sync-enabled:true}")
    private boolean enabled;

    /** 超过这个小时数没成功同步，启动时就补一次 */
    @Value("${ferry.ai.job-sync-compensate-hours:24}")
    private long compensateHours;

    /** 防重入：启动补偿与定时触发可能撞在一起 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 补偿用独立线程跑，不阻塞应用就绪，也不和 SSE 抢线程池 */
    private final ExecutorService compensator = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "job-sync-compensate");
        t.setDaemon(true);
        return t;
    });

    /**
     * 定时同步在架岗位。
     *
     * <p>cron 表达式可由 {@code ferry.ai.job-sync-cron} 覆盖，验证时把它调成
     * 每 20 秒一次（{@code 0/20 * * * * ?}）就能观察到执行日志。
     */
    @Scheduled(cron = "${ferry.ai.job-sync-cron:0 0 3 * * ?}")
    public void syncJobs() {
        if (!enabled) {
            log.debug("[job-sync] 定时同步已关闭（ferry.ai.job-sync-enabled=false）");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            log.info("[job-sync] 已有同步在执行，本轮跳过");
            return;
        }
        try {
            JobKnowledgeSyncService.SyncResult result = jobKnowledgeSyncService.sync();
            log.info("[job-sync] 在架 {} 条，新增 {}，更新 {}，未变 {}",
                    result.jobTotal(), result.created(), result.updated(), result.skipped());
            markSynced();
            if (result.hasChanges()) {
                boolean started = knowledgeRebuildJob.start();
                log.info("[job-sync] 检测到变更，触发索引重建：{}", started ? "已启动" : "已有任务在跑，跳过");
            }
        } catch (Exception e) {
            // 定时任务里抛异常会让后续调度静默失效（Spring 只打一条日志），必须自己吞掉并留痕
            log.error("[job-sync] 定时同步失败，本轮跳过", e);
        } finally {
            running.set(false);
        }
    }

    /**
     * 应用就绪后检查是否需要补一次同步。
     *
     * <p>为什么挂在 {@link ApplicationReadyEvent} 而不是 {@code @PostConstruct}：
     * 那时连接池与 Redis 未必就绪，同步会直接失败；而且同步要调 embedding 接口，
     * 放在启动路径上会拖慢容器 healthy 的时间。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void compensateOnStartup() {
        if (!enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = readLastSync();
        if (!shouldCompensate(last, now, compensateHours)) {
            log.debug("[job-sync] 上次同步在 {} 小时内，启动不补跑", compensateHours);
            return;
        }
        log.info("[job-sync] 上次成功同步{}，启动补偿一次",
                last == null ? "不存在" : "已超过 " + compensateHours + " 小时");
        compensator.execute(this::syncJobs);
    }

    /**
     * 判断启动时要不要补同步。
     *
     * <p>拆成静态方法是为了能直接单测：这是整个补偿逻辑里唯一有分支的地方，
     * 其余都是 IO。
     *
     * @param lastSyncMillis 上次成功同步时间；null 表示从未同步
     * @param nowMillis      当前时间
     * @param windowHours    容忍窗口（小时）；小于等于 0 表示每次都补
     * @return true 表示需要补
     */
    static boolean shouldCompensate(Long lastSyncMillis, long nowMillis, long windowHours) {
        if (lastSyncMillis == null) {
            return true;
        }
        if (windowHours <= 0) {
            return true;
        }
        return nowMillis - lastSyncMillis >= Duration.ofHours(windowHours).toMillis();
    }

    /**
     * 读上次同步时间。
     *
     * @return 毫秒时间戳；不存在或 Redis 不可用时返回 null
     */
    private Long readLastSync() {
        try {
            String raw = redis.opsForValue().get(LAST_SYNC_KEY);
            return raw == null ? null : Long.valueOf(raw);
        } catch (Exception e) {
            // Redis 挂了不该阻止同步：读不到就当作「从未同步」，代价是每次重启都补一次
            log.warn("[job-sync] 读取上次同步时间失败，按「从未同步」处理");
            return null;
        }
    }

    /** 记录一次成功同步。写失败只影响补偿判断，不影响本次同步结果。 */
    private void markSynced() {
        try {
            redis.opsForValue().set(LAST_SYNC_KEY, String.valueOf(System.currentTimeMillis()),
                    LAST_SYNC_TTL);
        } catch (Exception e) {
            log.warn("[job-sync] 记录同步时间失败，下次启动可能会重复补偿");
        }
    }
}
