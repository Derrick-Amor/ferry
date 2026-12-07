package seb.ai.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import seb.ai.model.ChunkHit;
import seb.ai.model.JobCriteria;
import seb.entity.Job;
import seb.mapper.JobMapper;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 检索结果后处理（去重 / 结构化过滤）的单测。
 *
 * <p>这两步夹在「向量召回」与「重排」之间，是纯集合运算，也是最容易
 * 悄悄写错的地方：去重写错会让同一个岗位在回答里被引两次 [1][3]；
 * 过滤写错会让「条件命中却答了不符合的岗位」。
 */
class KnowledgeRetrievalServiceImplTest {

    private JobMapper jobMapper;

    private KnowledgeRetrievalServiceImpl service;

    @BeforeEach
    void setUp() {
        jobMapper = mock(JobMapper.class);
        service = new KnowledgeRetrievalServiceImpl();
        ReflectionTestUtils.setField(service, "jobMapper", jobMapper);
    }

    // ---------------------------------------------------------------- 去重

    @Test
    @DisplayName("同一个岗位的多个分块只留最靠前的一条")
    void dedupeKeepsHighestRankedChunk() {
        ChunkHit a1 = hit(101L, 7L, "基本信息");
        ChunkHit b1 = hit(102L, 8L, "基本信息");
        ChunkHit a2 = hit(103L, 7L, "岗位描述");
        ChunkHit b2 = hit(104L, 8L, "岗位描述");

        List<ChunkHit> kept = service.dedupeByJob(List.of(a1, b1, a2, b2));

        assertThat(kept).extracting(ChunkHit::getChunkId)
                .as("入参已按相关度降序，保留先出现的那块")
                .containsExactly(101L, 102L);
    }

    @Test
    @DisplayName("课程分块（jobId 为空）不参与去重，全部保留")
    void dedupeKeepsNonJobChunks() {
        ChunkHit course = hit(200L, null, "课程正文");
        ChunkHit a1 = hit(101L, 7L, "基本信息");
        ChunkHit a2 = hit(103L, 7L, "岗位描述");

        List<ChunkHit> kept = service.dedupeByJob(List.of(course, a1, a2));

        assertThat(kept).extracting(ChunkHit::getChunkId).containsExactly(200L, 101L);
    }

    @Test
    @DisplayName("去重保持原有顺序")
    void dedupePreservesOrder() {
        List<ChunkHit> kept = service.dedupeByJob(List.of(
                hit(1L, 8L, "b"), hit(2L, 7L, "a"), hit(3L, 9L, "c")));

        assertThat(kept).extracting(ChunkHit::getChunkId).containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("空输入返回空，不抛异常")
    void dedupeHandlesEmpty() {
        assertThat(service.dedupeByJob(List.of())).isEmpty();
    }

    // ------------------------------------------------------------ 结构化过滤

    @Test
    @DisplayName("只保留满足硬条件的岗位分块")
    void filterKeepsOnlyMatchingJobs() {
        when(jobMapper.selectBatchIds(any())).thenReturn(Arrays.asList(
                job(7L, "杭州", "后端开发", "应届", "Java 后端"),
                job(8L, "杭州", "运维", "3-5年", "SRE")));

        JobCriteria criteria = new JobCriteria();
        criteria.setCity("杭州");
        criteria.getCategories().add("后端开发");

        List<ChunkHit> kept = service.filterByCriteria(
                List.of(hit(101L, 7L, "后端"), hit(102L, 8L, "运维")), criteria);

        assertThat(kept).extracting(ChunkHit::getJobId).containsExactly(7L);
    }

    @Test
    @DisplayName("一条都不符合时返回空——上游据此拒答，而不是硬答")
    void filterReturnsEmptyWhenNothingMatches() {
        when(jobMapper.selectBatchIds(any())).thenReturn(
                List.of(job(8L, "杭州", "运维", "3-5年", "SRE")));

        JobCriteria criteria = new JobCriteria();
        criteria.setCity("杭州");
        criteria.getCategories().add("算法");

        assertThat(service.filterByCriteria(List.of(hit(102L, 8L, "运维")), criteria)).isEmpty();
    }

    @Test
    @DisplayName("命中块全都没有 jobId 时直接返回空，不查库")
    void filterSkipsQueryWhenNoJobId() {
        JobCriteria criteria = new JobCriteria();
        criteria.setCity("杭州");

        assertThat(service.filterByCriteria(List.of(hit(200L, null, "课程")), criteria)).isEmpty();
        verify(jobMapper, never()).selectBatchIds(any());
    }

    @Test
    @DisplayName("按去重后的 jobId 批量查一次，不逐条查")
    @SuppressWarnings("unchecked")
    void filterQueriesOnceWithDistinctIds() {
        when(jobMapper.selectBatchIds(any())).thenReturn(Arrays.asList(
                job(7L, "杭州", "后端开发", "应届", "Java 后端")));

        JobCriteria criteria = new JobCriteria();
        criteria.setCity("杭州");
        service.filterByCriteria(List.of(
                hit(101L, 7L, "基本信息"), hit(103L, 7L, "岗位描述")), criteria);

        ArgumentCaptor<Collection> captor = ArgumentCaptor.forClass(Collection.class);
        verify(jobMapper).selectBatchIds(captor.capture());
        assertThat(captor.getValue()).as("两个块属于同一岗位，只查一次且 id 去重")
                .hasSize(1).contains(7L);
    }

    @Test
    @DisplayName("岗位已被删除（查不到）时该块被丢弃")
    void filterDropsOrphanChunk() {
        when(jobMapper.selectBatchIds(any())).thenReturn(List.of());

        JobCriteria criteria = new JobCriteria();
        criteria.setInternOnly(true);

        assertThat(service.filterByCriteria(List.of(hit(101L, 7L, "残块")), criteria)).isEmpty();
    }

    @Test
    @DisplayName("引用前按职位现状过滤：下架/软删/查不到都丢弃，非职位命中保留")
    void dropClosedJobsUsesCurrentJobStatus() {
        Job online = job(7L, "杭州", "后端开发", "应届", "Java 后端");
        online.setStatus(1);
        online.setDeleted(0);
        Job offline = job(8L, "杭州", "运维", "3-5年", "SRE");
        offline.setStatus(2);
        offline.setDeleted(0);
        Job deleted = job(9L, "杭州", "算法", "应届", "算法工程师");
        deleted.setStatus(1);
        deleted.setDeleted(1);
        when(jobMapper.selectBatchIds(any())).thenReturn(List.of(online, offline, deleted));

        List<ChunkHit> kept = service.dropClosedJobs(List.of(
                hit(1L, 7L, "在架"), hit(2L, 8L, "下架"), hit(3L, 9L, "已删除"),
                hit(4L, null, "课程正文"), hit(5L, 10L, "查不到")));

        assertThat(kept).extracting(ChunkHit::getChunkId).containsExactly(1L, 4L);
    }

    @Test
    @DisplayName("全部是非职位命中时不查 job 表")
    void dropClosedJobsSkipsQueryWithoutJobIds() {
        List<ChunkHit> hits = List.of(hit(1L, null, "课程 A"), hit(2L, null, "课程 B"));

        assertThat(service.dropClosedJobs(hits)).hasSize(2);
        verify(jobMapper, never()).selectBatchIds(any());
    }

    private static ChunkHit hit(Long chunkId, Long jobId, String content) {
        ChunkHit hit = new ChunkHit();
        hit.setChunkId(chunkId);
        hit.setDocId(chunkId);
        hit.setJobId(jobId);
        hit.setContent(content);
        hit.setVectorScore(0.9d);
        return hit;
    }

    private static Job job(Long id, String city, String category, String experience, String name) {
        Job job = new Job();
        job.setId(id);
        job.setCity(city);
        job.setJobCategory(category);
        job.setExperience(experience);
        job.setJobName(name);
        return job;
    }
}
