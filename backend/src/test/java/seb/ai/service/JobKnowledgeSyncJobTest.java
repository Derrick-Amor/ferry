package seb.ai.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 启动补偿的判定逻辑。
 *
 * <p>只测这一条分支：补偿本身是 IO（查库、调 embedding、触发重建），
 * 真正的风险在于「该补的没补」或「每次重启都补一遍」——前者让知识库长期过期，
 * 后者让开发机反复烧 embedding。这两种错都由 {@code shouldCompensate} 决定。
 */
class JobKnowledgeSyncJobTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    @DisplayName("从未同步过：必须补")
    void neverSynced() {
        assertThat(JobKnowledgeSyncJob.shouldCompensate(null, NOW, 24)).isTrue();
    }

    @Test
    @DisplayName("23 小时前同步过：不补，等今晚的定时任务")
    void withinWindow() {
        long last = NOW - Duration.ofHours(23).toMillis();
        assertThat(JobKnowledgeSyncJob.shouldCompensate(last, NOW, 24)).isFalse();
    }

    @Test
    @DisplayName("刚好 24 小时：算错过，补")
    void exactlyAtWindow() {
        long last = NOW - Duration.ofHours(24).toMillis();
        assertThat(JobKnowledgeSyncJob.shouldCompensate(last, NOW, 24)).isTrue();
    }

    @Test
    @DisplayName("超过 24 小时（比如隔了两天才开机）：补")
    void beyondWindow() {
        long last = NOW - Duration.ofHours(49).toMillis();
        assertThat(JobKnowledgeSyncJob.shouldCompensate(last, NOW, 24)).isTrue();
    }

    @Test
    @DisplayName("窗口配成 0：每次启动都补（验证时用）")
    void zeroWindowAlwaysCompensates() {
        assertThat(JobKnowledgeSyncJob.shouldCompensate(NOW, NOW, 0)).isTrue();
    }
}
