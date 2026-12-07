package seb.ai.service;

import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import seb.entity.Job;
import seb.entity.KnowledgeDoc;
import seb.mapper.JobMapper;
import seb.mapper.KnowledgeDocMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 岗位知识同步：把 {@code job} 表里在架的职位写成可检索的知识文档。
 *
 * <p>为什么不直接拿数据库字段做检索：{@code job} 表的字段是给结构化查询用的
 * （按城市筛、按薪资排序），而用户问的是自然语言（「杭州有没有不加班的后端岗」）。
 * 把一条职位拼成一段带标题的正文再向量化，才能被语义检索命中；
 * 引用时又能顺着 {@code knowledge_doc.job_id} 跳回岗位详情，两头都不丢。
 *
 * <p>同步只负责 MySQL 这一段，向量化交给 {@link KnowledgeRebuildJob}：
 * 24 条职位逐条调 embedding 要十几秒，放在 HTTP 请求里会被 Nginx 超时截断。
 */
@Service
public class JobKnowledgeSyncService {

    private static final Logger log = LoggerFactory.getLogger(JobKnowledgeSyncService.class);

    /** 职位来源类型 */
    private static final int SOURCE_TYPE_JOB = 2;

    /** 在架状态 */
    private static final int JOB_ONLINE = 1;

    @Resource
    private JobMapper jobMapper;

    @Resource
    private KnowledgeDocMapper knowledgeDocMapper;

    /**
     * 同步在架职位。
     *
     * <p>三类处理：
     * <ul>
     *   <li>新职位 → 插入 knowledge_doc；</li>
     *   <li>内容变了（SHA-256 不同）→ 更新正文与哈希；</li>
     *   <li>已下架/删除的职位 → 把对应文档置为禁用（不删，保留向量，
     *       重新上架时改回启用即可，也避免误删历史引用）。</li>
     * </ul>
     *
     * @return 同步统计
     */
    public SyncResult sync() {
        List<Job> jobs = jobMapper.selectList(
                new LambdaQueryWrapper<Job>()
                        .eq(Job::getStatus, JOB_ONLINE)
                        // 软删职位不再进知识库：否则管理员删除后，岗位问答仍会引用它
                        .eq(Job::getDeleted, 0)
                        .orderByAsc(Job::getId));

        List<KnowledgeDoc> existing = knowledgeDocMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDoc>().eq(KnowledgeDoc::getSourceType, SOURCE_TYPE_JOB));
        Set<Long> onlineJobIds = new HashSet<>();
        int created = 0, updated = 0, skipped = 0, disabled = 0;

        for (Job job : jobs) {
            onlineJobIds.add(job.getId());
            String content = JobKnowledgeText.content(job);
            String hash = DigestUtil.sha256Hex(content);
            KnowledgeDoc doc = existing.stream()
                    .filter(d -> job.getId().equals(d.getJobId()))
                    .findFirst().orElse(null);

            if (doc == null) {
                KnowledgeDoc row = new KnowledgeDoc();
                row.setTitle(JobKnowledgeText.title(job));
                row.setContent(content);
                row.setSourceType(SOURCE_TYPE_JOB);
                row.setJobId(job.getId());
                row.setContentHash(hash);
                row.setChunkCount(0);
                row.setStatus(1);
                knowledgeDocMapper.insert(row);
                created++;
            } else if (!hash.equals(doc.getContentHash()) || doc.getStatus() == null || doc.getStatus() != 1) {
                doc.setTitle(JobKnowledgeText.title(job));
                doc.setContent(content);
                doc.setContentHash(hash);
                doc.setStatus(1);
                knowledgeDocMapper.updateById(doc);
                updated++;
            } else {
                skipped++;
            }
        }

        // 已下架或已删除的职位：禁用文档，避免旧岗位继续被引用
        for (KnowledgeDoc doc : existing) {
            if (doc.getJobId() != null && !onlineJobIds.contains(doc.getJobId())
                    && doc.getStatus() != null && doc.getStatus() == 1) {
                knowledgeDocMapper.update(null, new LambdaUpdateWrapper<KnowledgeDoc>()
                        .eq(KnowledgeDoc::getId, doc.getId())
                        .set(KnowledgeDoc::getStatus, 0));
                disabled++;
            }
        }

        SyncResult result = new SyncResult(created, updated, skipped, disabled, jobs.size());
        log.info("[job-sync] 在架职位 {} 条：新增 {}，更新 {}，未变 {}，下架禁用 {}", jobs.size(), created, updated, skipped, disabled);
        return result;
    }

    /**
     * 同步结果。
     *
     * @param created 新增文档数
     * @param updated 更新文档数
     * @param skipped 未变化数
     * @param disabled 因下架而禁用的文档数
     * @param jobTotal 在架职位总数
     */
    public record SyncResult(int created, int updated, int skipped, int disabled, int jobTotal) {

        /**
         * 是否有需要重建索引的变更。
         *
         * @return true 表示新增或更新过文档
         */
        public boolean hasChanges() {
            return created + updated > 0;
        }
    }
}
