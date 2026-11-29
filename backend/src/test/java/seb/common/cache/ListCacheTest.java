package seb.common.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.PageResult;
import seb.dto.CourseQuery;
import seb.entity.Course;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 列表缓存的单测。
 *
 * <p>缓存这类「加了看不出区别、坏了也未必报错」的代码最需要测试：
 * 命中路径要证明真的省了查询，降级路径要证明 Redis 挂了不影响列表页。
 */
class ListCacheTest {

    private StringRedisTemplate redis;

    private ValueOperations<String, String> ops;

    private ListCache cache;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);

        cache = new ListCache();
        ReflectionTestUtils.setField(cache, "redis", redis);
        ReflectionTestUtils.setField(cache, "json", json);
        ReflectionTestUtils.setField(cache, "enabled", true);
        ReflectionTestUtils.setField(cache, "ttlSeconds", 60L);
    }

    @Test
    @DisplayName("同样的查询得到同样的指纹，不同查询不串味")
    void fingerprintIsStableAndDistinct() {
        CourseQuery a = new CourseQuery();
        a.setPage(1L);
        a.setSize(10L);

        CourseQuery same = new CourseQuery();
        same.setPage(1L);
        same.setSize(10L);

        CourseQuery otherPage = new CourseQuery();
        otherPage.setPage(2L);
        otherPage.setSize(10L);

        CourseQuery otherFilter = new CourseQuery();
        otherFilter.setPage(1L);
        otherFilter.setSize(10L);
        otherFilter.setKeyword("Java");

        assertThat(cache.fingerprint(a)).isEqualTo(cache.fingerprint(same));
        assertThat(cache.fingerprint(a))
                .as("翻页参数没进指纹就会串页")
                .isNotEqualTo(cache.fingerprint(otherPage));
        assertThat(cache.fingerprint(a)).isNotEqualTo(cache.fingerprint(otherFilter));
        assertThat(cache.fingerprint(a)).hasSize(16);
    }

    @Test
    @DisplayName("命中时直接返回缓存结果，不用回源")
    void returnsCachedValue() {
        String fp = cache.fingerprint(new CourseQuery());
        Course course = new Course();
        course.setId(1L);
        course.setCourseName("Java 基础");

        when(ops.get("ferry:list:course:ver")).thenReturn("3");
        when(ops.get("ferry:list:course:3:" + fp))
                .thenReturn(writeJson(new PageResult<>(List.of(course), 42L)));

        PageResult<Course> hit = cache.get("course", fp, Course.class);

        assertThat(hit).isNotNull();
        assertThat(hit.getTotal()).isEqualTo(42L);
        assertThat(hit.getList()).singleElement()
                .extracting(Course::getCourseName).isEqualTo("Java 基础");
    }

    @Test
    @DisplayName("未命中返回 null，由调用方回源")
    void returnsNullOnMiss() {
        when(ops.get("ferry:list:course:ver")).thenReturn(null);
        when(ops.get("ferry:list:course:0:" + cache.fingerprint(new CourseQuery()))).thenReturn(null);

        assertThat(cache.get("course", cache.fingerprint(new CourseQuery()), Course.class)).isNull();
    }

    @Test
    @DisplayName("写入按配置的 TTL，key 带当前版本号")
    void putUsesVersionInKeyAndTtl() {
        CourseQuery q = new CourseQuery();
        String fp = cache.fingerprint(q);
        when(ops.get("ferry:list:job:ver")).thenReturn("7");

        cache.put("job", fp, new PageResult<>(List.of(), 0L));

        verify(ops).set(eq("ferry:list:job:7:" + fp), anyString(), eq(Duration.ofSeconds(60)));
    }

    @Test
    @DisplayName("失效只递增版本号，不删键")
    void invalidateOnlyBumpsVersion() {
        cache.invalidate("course");

        verify(ops).increment("ferry:list:course:ver");
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("Redis 抛异常时返回 null，并短路一段时间不再尝试")
    void degradesOnRedisFailure() {
        when(ops.get(anyString())).thenThrow(new RuntimeException("connection refused"));

        assertThat(cache.get("course", "fp", Course.class)).isNull();
        assertThat(cache.get("course", "fp2", Course.class))
                .as("降级期内第二次调用应直接返回 null，不再等一次连接超时")
                .isNull();

        verify(ops, times(1)).get(anyString());
    }

    @Test
    @DisplayName("开关关掉时完全不碰 Redis")
    void disabledSkipsRedis() {
        ReflectionTestUtils.setField(cache, "enabled", false);

        assertThat(cache.get("course", "fp", Course.class)).isNull();
        cache.put("course", "fp", new PageResult<>(List.of(), 0L));
        cache.invalidate("course");

        verify(redis, never()).opsForValue();
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
