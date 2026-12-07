package seb.common.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import seb.common.PageResult;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * 分页列表的读缓存：课程列表、岗位列表（含 total）。
 *
 * <p>为什么值得缓存：慢 SQL 诊断（HANDOFF §7.2）显示单条 SQL 都不慢，
 * 成本在<b>调用次数</b>——一次翻页要打两条 SQL（`COUNT(*)` + `LIMIT`），
 * 累积 3000+ 次调用。缓存整个 {@link PageResult} 等于把两条 SQL 一起省掉，
 * 这也是为什么不去分别缓存 list 和 count：两者必须同时失效，拆开只会多个不一致的窗口。
 *
 * <p><b>失效用版本号，不用删键。</b>key 里带一个每命名空间自增的版本，
 * 写操作只 {@code INCR} 一下：不用 {@code SCAN} 找键、不用 {@code DEL} 一堆键，
 * 旧键靠 TTL 自然淘汰。副作用是写入路径的耗时与缓存条目数无关。
 *
 * <p><b>Redis 挂了不能拖垮列表页。</b>所有 Redis 操作都包在 try/catch 里，
 * 失败就当作未命中直接回源；并短路 30 秒不再尝试，避免每次请求都等一遍连接超时。
 * 缓存是加速手段，不是正确性依赖——这条边界比缓存本身重要。
 */
@Component
public class ListCache {

    private static final Logger log = LoggerFactory.getLogger(ListCache.class);

    /** key 形如 ferry:list:course:7:3f2a9c…；版本号在中间，便于用 KEYS 排查 */
    private static final String KEY_PREFIX = "ferry:list:";

    /** 版本号键后缀：ferry:list:course:ver */
    private static final String VERSION_SUFFIX = ":ver";

    /** 降级后多久再试 Redis。太长会让 Redis 恢复后仍在回源，太短会在故障时反复等超时 */
    private static final long DEGRADE_MS = 30_000L;

    @Resource
    private StringRedisTemplate redis;

    @Resource
    private ObjectMapper json;

    @Value("${ferry.cache.list-enabled:true}")
    private boolean enabled;

    /** 列表缓存的存活时间。计数类字段（收藏数、报名数）的陈旧上限就是它 */
    @Value("${ferry.cache.list-ttl-seconds:60}")
    private long ttlSeconds;

    /** 降级截止时间戳；大于当前时间表示「刚失败过，先别试了」 */
    private volatile long degradedUntil = 0L;

    /**
     * 读缓存。
     *
     * @param namespace 命名空间，如 course / job
     * @param fingerprint 查询条件指纹，见 {@link #fingerprint(Object)}
     * @param itemType  列表元素类型，用于反序列化
     * @return 命中时返回缓存的分页结果；未命中或 Redis 不可用时返回 null
     */
    public <T> PageResult<T> get(String namespace, String fingerprint, Class<T> itemType) {
        if (!usable()) {
            return null;
        }
        try {
            String payload = redis.opsForValue().get(key(namespace, fingerprint, version(namespace)));
            if (payload == null) {
                return null;
            }
            return json.readValue(payload,
                    json.getTypeFactory().constructParametricType(PageResult.class, itemType));
        } catch (Exception e) {
            degrade("读", e);
            return null;
        }
    }

    /**
     * 写缓存。失败不影响主流程。
     *
     * @param namespace 命名空间
     * @param fingerprint 查询条件指纹
     * @param value 分页结果
     */
    public <T> void put(String namespace, String fingerprint, PageResult<T> value) {
        if (!usable() || value == null) {
            return;
        }
        try {
            // 先取版本再写：期间若有写操作把版本推高，这条会写在旧版本下，
            // 再也没人读到，等 TTL 自己过期。宁可多一条垃圾键，也不锁。
            String key = key(namespace, fingerprint, version(namespace));
            redis.opsForValue().set(key, json.writeValueAsString(value), Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            degrade("写", e);
        }
    }

    /**
     * 让某个命名空间的缓存整体失效。
     *
     * <p>只递增版本号，不删键。调用点都在「会影响列表可见性」的写入之后，
     * 例如审核通过/驳回导致课程、岗位上架或下架。
     *
     * @param namespace 命名空间
     */
    public void invalidate(String namespace) {
        if (!usable()) {
            return;
        }
        try {
            redis.opsForValue().increment(versionKey(namespace));
            log.info("[list-cache] {} 版本号已递增，旧条目等 TTL 过期", namespace);
        } catch (Exception e) {
            degrade("失效", e);
        }
    }

    /**
     * 把查询条件压成固定长度的指纹。
     *
     * <p>直接把查询对象 JSON 化再取 sha256：字段增删自动跟进，不用维护
     * 「哪些参数会影响结果」的清单——漏掉一个参数就会让两种查询串味，
     * 这类 bug 极难发现。
     *
     * @param query 查询对象
     * @return 16 位十六进制指纹
     */
    public String fingerprint(Object query) {
        try {
            byte[] raw = json.writeValueAsBytes(query);
            return HexFormat.of().formatHex(sha256().digest(raw)).substring(0, 16);
        } catch (Exception e) {
            // 序列化失败不该让请求挂掉：退化成对象自带的 toString，缓存退化为「几乎不命中」
            log.warn("[list-cache] 查询条件无法序列化，改用 toString 做指纹", e);
            return Integer.toHexString(String.valueOf(query).hashCode());
        }
    }

    private boolean usable() {
        if (!enabled) {
            return false;
        }
        long now = System.currentTimeMillis();
        return now >= degradedUntil;
    }

    private String key(String namespace, String fingerprint, String version) {
        return KEY_PREFIX + namespace + ":" + version + ":" + fingerprint;
    }

    private String versionKey(String namespace) {
        return KEY_PREFIX + namespace + VERSION_SUFFIX;
    }

    private String version(String namespace) {
        String v = redis.opsForValue().get(versionKey(namespace));
        return v == null ? "0" : v;
    }

    private void degrade(String action, Exception e) {
        degradedUntil = System.currentTimeMillis() + DEGRADE_MS;
        log.warn("[list-cache] {}失败，{} 秒内直接回源：{}", action, DEGRADE_MS / 1000, e.toString());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }
}
