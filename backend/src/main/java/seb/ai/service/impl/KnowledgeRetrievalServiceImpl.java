package seb.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import seb.ai.model.ChunkHit;
import seb.ai.model.JobCriteria;
import seb.ai.service.JobKnowledgeText;
import seb.ai.service.KnowledgeRetrievalService;
import seb.ai.service.RerankService;
import seb.entity.Job;
import seb.entity.KnowledgeChunk;
import seb.entity.KnowledgeDoc;
import seb.mapper.JobMapper;
import seb.mapper.KnowledgeChunkMapper;
import seb.mapper.KnowledgeDocMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link KnowledgeRetrievalService} 的实现。
 *
 * <p>四步，顺序不能换：
 * <ol>
 *   <li><b>向量召回</b>：{@code topK=8}。把 {@code sourceType} 作为过滤表达式下推给
 *       Redis——岗位咨询只允许命中职位描述，不能让课程正文混进来。过滤是索引级的，
 *       不是召回后再筛，所以不会出现「岗位被教程挤掉」。</li>
 *   <li><b>回补原文</b>：拿 {@code Document.getId()}（= chunkId）批量 {@code IN} 查
 *       {@code knowledge_chunk}，再查 {@code knowledge_doc} 拿标题与归属。
 *       这一步同时把「文档已禁用/已删除」的脏命中过滤掉。</li>
 *   <li><b>重排</b>：把候选块原文送 bge-reranker，按 0~1 相关度重排并截到 topN。</li>
 *   <li><b>降级</b>：重排服务不可用时保持向量序，{@code rerankScore} 留空，
 *       由上层用「无重排」的策略决定是否拒答。</li>
 * </ol>
 */
@Service
public class KnowledgeRetrievalServiceImpl implements KnowledgeRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeRetrievalServiceImpl.class);

    /** 职位来源类型 */
    private static final int SOURCE_TYPE_JOB = 2;

    @Resource
    private VectorStore vectorStore;

    @Resource
    private KnowledgeChunkMapper knowledgeChunkMapper;

    @Resource
    private KnowledgeDocMapper knowledgeDocMapper;

    @Resource
    private RerankService rerankService;

    @Resource
    private JobMapper jobMapper;

    @Value("${ferry.ai.retrieve-top-k:8}")
    private int defaultTopK;

    @Value("${ferry.ai.rerank-top-n:4}")
    private int defaultTopN;

    /** 带硬条件时最多从库里枚举多少条岗位。24 条的量级远到不了，留上限是防数据涨起来后一次拉几千条 */
    private static final int MAX_CRITERIA_JOBS = 40;

    @Override
    public List<ChunkHit> retrieve(String query, Integer sourceType, JobCriteria criteria, int topK, int topN) {
        return retrieve(query, sourceType, criteria, null, topK, topN);
    }

    @Override
    public Retrieval retrieveDetailed(String query, Integer sourceType, JobCriteria criteria,
                                      List<Long> jobIds, int topK, int topN) {
        if (query == null || query.isBlank()) {
            return new Retrieval(List.of(), 0);
        }
        boolean jobScope = sourceType == null || Integer.valueOf(SOURCE_TYPE_JOB).equals(sourceType);
        boolean hasCondition = criteria != null && criteria.hasAny();
        boolean bounded = jobIds != null && !jobIds.isEmpty();

        // 有硬条件时，候选集由数据库枚举，语义只负责排序。
        // 只靠向量召回再去筛城市，泛问句（「深圳有哪些岗位」）根本召回不全：
        // 实测库里 8 条深圳岗位，topK=60 里只进来 1 条，剩下 7 条被
        // 「语义上更像岗位描述」的其它城市岗位挤掉了。这不是模型的问题，是候选集的问题。
        if (jobScope && hasCondition && !bounded) {
            return retrieveByCriteria(query, criteria, topN > 0 ? topN : defaultTopN);
        }

        List<ChunkHit> hits = retrieve(query, sourceType, criteria, jobIds, topK, topN);
        return new Retrieval(hits, hits.size());
    }

    /**
     * 按硬条件从库里枚举岗位，再按语义排序。
     *
     * <p>SQL 只做能下推的条件（城市集合、实习），方向与经验用
     * {@link JobCriteria#matches} 在 Java 里判——方向是「包含任一」的集合语义，
     * 塞进 SQL 会变成一串 OR LIKE，不如交给已经写好的判定。
     *
     * <p>岗位刚上架、知识文档还没同步时，直接按 {@code job} 表拼正文兜底，
     * 避免「职位页有、AI 说没有」再次出现。
     *
     * @param query    用户问题
     * @param criteria 硬条件
     * @param n        交给模型的条数
     * @return 命中与符合条件的总数
     */
    Retrieval retrieveByCriteria(String query, JobCriteria criteria, int n) {
        LambdaQueryWrapper<Job> wrapper = new LambdaQueryWrapper<Job>()
                .eq(Job::getStatus, 1)
                // 枚举型回答直接按记录拼装，软删职位必须排除，否则会念出已删除的岗位
                .eq(Job::getDeleted, 0);
        if (!criteria.getCities().isEmpty()) {
            wrapper.in(Job::getCity, criteria.getCities());
        }
        if (criteria.isInternOnly()) {
            wrapper.like(Job::getJobName, "实习");
        }
        wrapper.orderByDesc(Job::getListTime);

        List<Job> candidates = jobMapper.selectList(wrapper);
        List<Job> matched = candidates == null ? List.of()
                : candidates.stream().filter(criteria::matches).limit(MAX_CRITERIA_JOBS).toList();
        if (matched.isEmpty()) {
            log.info("[retrieve] 条件 {} 在库里没有对应岗位", criteria);
            return new Retrieval(List.of(), 0);
        }

        List<Long> jobIds = matched.stream().map(Job::getId).toList();
        Map<Long, KnowledgeDoc> docByJob = new HashMap<>();
        for (KnowledgeDoc doc : knowledgeDocMapper.selectList(new LambdaQueryWrapper<KnowledgeDoc>()
                .eq(KnowledgeDoc::getSourceType, SOURCE_TYPE_JOB)
                .eq(KnowledgeDoc::getStatus, 1)
                .in(KnowledgeDoc::getJobId, jobIds))) {
            docByJob.putIfAbsent(doc.getJobId(), doc);
        }
        Map<Long, Long> firstChunkByDoc = new HashMap<>();
        if (!docByJob.isEmpty()) {
            List<Long> docIds = docByJob.values().stream().map(KnowledgeDoc::getId).toList();
            for (KnowledgeChunk chunk : knowledgeChunkMapper.selectList(new LambdaQueryWrapper<KnowledgeChunk>()
                    .in(KnowledgeChunk::getDocId, docIds)
                    .orderByAsc(KnowledgeChunk::getChunkNo))) {
                firstChunkByDoc.putIfAbsent(chunk.getDocId(), chunk.getId());
            }
        }

        List<ChunkHit> hits = new ArrayList<>(matched.size());
        for (Job job : matched) {
            KnowledgeDoc doc = docByJob.get(job.getId());
            ChunkHit hit = new ChunkHit();
            hit.setJobId(job.getId());
            hit.setSourceType(SOURCE_TYPE_JOB);
            hit.setChunkNo(0);
            hit.setCity(job.getCity());
            hit.setSalary(JobKnowledgeText.formatSalary(job.getSalaryMin(), job.getSalaryMax()));
            if (doc != null) {
                hit.setDocId(doc.getId());
                hit.setTitle(doc.getTitle());
                hit.setContent(doc.getContent());
                // 引用卡片要一个稳定 id；文档存在但分块还没建时用负数兜底，保证前端列表 key 唯一
                hit.setChunkId(firstChunkByDoc.getOrDefault(doc.getId(), -job.getId()));
            } else {
                hit.setTitle(JobKnowledgeText.title(job));
                hit.setContent(JobKnowledgeText.content(job));
                hit.setChunkId(-job.getId());
            }
            hits.add(hit);
        }

        // 语义只负责排序：条数不多时重排足够快，且能让最贴合问题的排前面
        List<String> contents = hits.stream().map(ChunkHit::getContent).toList();
        List<RerankService.Score> scores = rerankService.rerank(query, contents, n);
        List<ChunkHit> ranked;
        if (scores.isEmpty()) {
            log.warn("[retrieve] 重排不可用，按上架时间返回 {} 条", Math.min(n, hits.size()));
            ranked = new ArrayList<>(hits.subList(0, Math.min(n, hits.size())));
        } else {
            ranked = new ArrayList<>(scores.size());
            for (RerankService.Score score : scores) {
                ChunkHit hit = hits.get(score.index());
                hit.setRerankScore(score.score());
                ranked.add(hit);
            }
        }
        log.info("[retrieve] 条件 {} 命中 {} 条岗位，交给模型 {} 条", criteria, matched.size(), ranked.size());
        return new Retrieval(ranked, matched.size());
    }

    @Override
    public List<ChunkHit> retrieve(String query, Integer sourceType, JobCriteria criteria,
                                   List<Long> jobIds, int topK, int topN) {
        int k = topK > 0 ? topK : defaultTopK;
        int n = topN > 0 ? topN : defaultTopN;
        if (query == null || query.isBlank()) {
            return List.of();
        }

        // 1) 向量召回
        SearchRequest.Builder request = SearchRequest.builder().query(query).topK(k);
        if (sourceType != null) {
            // 岗位咨询必须把课程正文挡在外面：问「有没有 Java 岗」时，
            // 一段讲 Java 语法的课程正文在语义上比岗位描述更接近问题
            request.filterExpression("sourceType == " + sourceType);
        }
        // 检索失败必须降级成「空召回」而不是抛出去：
        // 索引没建起来时（VectorStoreConfig 的初始化失败只打日志不阻断启动），
        // similaritySearch 会抛 JedisDataException: Unknown Index name。
        // 冒到 controller 就是 500——等于把「容器起不来」换成「一起来、一问就 500」，
        // 反而更难解释。空召回会让上层走「没有符合条件的资料」分支：岗位问答如实拒答，
        // 学习答疑只丢检索资料、仍能照常生成。
        List<Document> docs;
        try {
            docs = vectorStore.similaritySearch(request.build());
        } catch (Exception e) {
            log.error("[retrieve] 向量检索失败，本次降级为空召回"
                    + "（索引可能未初始化，见启动日志里 [vectorstore] 那条）", e);
            return List.of();
        }
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }

        // 保持召回顺序，同时记下向量分：重排降级时它就是排序依据
        Map<Long, Double> vectorScores = new LinkedHashMap<>();
        for (Document doc : docs) {
            Long chunkId = parseId(doc.getId());
            if (chunkId == null || vectorScores.containsKey(chunkId)) {
                continue;
            }
            Object raw = doc.getMetadata() == null ? null : doc.getMetadata().get("vector_score");
            vectorScores.put(chunkId, raw instanceof Number num ? num.doubleValue() : 0d);
        }
        if (vectorScores.isEmpty()) {
            return List.of();
        }

        // 2) 回补原文：以 MySQL 为准，向量库只负责「找得到」
        List<KnowledgeChunk> chunks = knowledgeChunkMapper.selectBatchIds(vectorScores.keySet());
        if (chunks == null || chunks.isEmpty()) {
            return List.of();
        }
        Map<Long, KnowledgeChunk> chunkMap = new HashMap<>();
        for (KnowledgeChunk chunk : chunks) {
            chunkMap.put(chunk.getId(), chunk);
        }
        List<Long> docIds = chunks.stream().map(KnowledgeChunk::getDocId).distinct().toList();
        Map<Long, KnowledgeDoc> docMap = new HashMap<>();
        for (KnowledgeDoc doc : knowledgeDocMapper.selectBatchIds(docIds)) {
            docMap.put(doc.getId(), doc);
        }

        List<ChunkHit> hits = new ArrayList<>();
        for (Map.Entry<Long, Double> entry : vectorScores.entrySet()) {
            KnowledgeChunk chunk = chunkMap.get(entry.getKey());
            if (chunk == null) {
                continue;
            }
            KnowledgeDoc doc = docMap.get(chunk.getDocId());
            // 文档被禁用或已删除：向量还在，但不该再被引用
            if (doc == null || doc.getStatus() == null || doc.getStatus() != 1) {
                continue;
            }
            ChunkHit hit = new ChunkHit();
            hit.setChunkId(chunk.getId());
            hit.setDocId(doc.getId());
            hit.setTitle(doc.getTitle());
            hit.setSourceType(doc.getSourceType());
            hit.setJobId(doc.getJobId());
            hit.setChunkNo(chunk.getChunkNo());
            hit.setContent(chunk.getContent());
            hit.setVectorScore(entry.getValue());
            hits.add(hit);
        }
        if (hits.isEmpty()) {
            return List.of();
        }

        // 2.4) 职位时效性：知识库同步是每天一次，管理员下架/删除后文档可能还没被禁用。
        // 这里按 job 表现状再过滤一次，保证「在架」是引用前的硬条件。
        hits = dropClosedJobs(hits);
        if (hits.isEmpty()) {
            return List.of();
        }

        // 2.5) 追问收敛：只保留上一轮引用到的岗位。放在重排之前，
        // 让重排在这几条里面挑，而不是先选出全库最像的再筛掉。
        if (jobIds != null && !jobIds.isEmpty()) {
            Set<Long> allowed = new HashSet<>(jobIds);
            hits = hits.stream()
                    .filter(h -> h.getJobId() != null && allowed.contains(h.getJobId()))
                    .collect(Collectors.toCollection(ArrayList::new));
            log.info("[retrieve] 追问上下文限定 {} 条岗位，命中 {} 条", allowed.size(), hits.size());
            if (hits.isEmpty()) {
                return List.of();
            }
        }

        // 3) 结构化过滤：城市 / 方向 / 经验是硬条件，不能靠语义“差不多”
        if (criteria != null && criteria.hasAny()) {
            hits = filterByCriteria(hits, criteria);
            log.info("[retrieve] 条件 {} 命中 {} 条", criteria, hits.size());
            if (hits.isEmpty()) {
                return List.of();
            }
        }

        // 4) 重排
        List<String> contents = hits.stream().map(ChunkHit::getContent).toList();
        List<RerankService.Score> scores = rerankService.rerank(query, contents, n);
        if (scores.isEmpty()) {
            // 5) 降级：重排不可用时按向量序截断，rerankScore 保持 null
            log.warn("[retrieve] 重排不可用，按向量序返回 {} 条", Math.min(n, hits.size()));
            return hits.size() > n ? new ArrayList<>(hits.subList(0, n)) : hits;
        }

        List<ChunkHit> ranked = new ArrayList<>(scores.size());
        for (RerankService.Score score : scores) {
            ChunkHit hit = hits.get(score.index());
            hit.setRerankScore(score.score());
            ranked.add(hit);
        }
        // 岗位文档按「基本信息 / 岗位描述」切成两块，两块都命中的话
        // 同一个岗位会在引用列表里出现两次，回答里也会被引两次（[1][3]）。
        // 岗位场景按 jobId 去重，只留分最高的那一块。
        if (Integer.valueOf(SOURCE_TYPE_JOB).equals(sourceType)) {
            ranked = dedupeByJob(ranked);
        }
        log.info("[retrieve] sourceType={} 候选 {} 条，重排保留 {} 条，top={}",
                sourceType, hits.size(), ranked.size(),
                ranked.isEmpty() ? "-" : String.format("%.4f", ranked.get(0).getRerankScore()));
        return ranked;
    }

    /**
     * 按职位去重：同一岗位只保留相关度最高的那一个分块。
     *
     * @param hits 已按相关度降序的命中
     * @return 去重后的命中
     */
    // 包级可见：纯函数，单测直接调用（同 jobId 两块都命中会让引用列表出现两次）
    List<ChunkHit> dedupeByJob(List<ChunkHit> hits) {
        List<ChunkHit> kept = new ArrayList<>(hits.size());
        Set<Long> seenJobs = new HashSet<>();
        for (ChunkHit hit : hits) {
            Long jobId = hit.getJobId();
            if (jobId == null) {
                kept.add(hit);
                continue;
            }
            if (seenJobs.add(jobId)) {
                kept.add(hit);
            }
        }
        return kept;
    }

    /**
     * 按职位字段过滤命中块。
     *
     * <p>命中块只带 {@code jobId}，城市与方向在 {@code job} 表上，
     * 所以这里批量捞一次职位再判断。24 条岗位的量级下，这比给向量库
     * 再加 4 个 metadata 字段（还要整库重 embedding）划算得多；
     * 岗位涨到几千条时，应该把条件写进 {@code filterExpression} 下推给 Redis。
     *
     * @param hits     命中块
     * @param criteria 硬条件
     * @return 过滤后的命中块
     */
    // 包级可见：单测注入 mock JobMapper 直接验证「条件命中即答、不命中即丢弃」
    List<ChunkHit> filterByCriteria(List<ChunkHit> hits, JobCriteria criteria) {
        List<Long> jobIds = hits.stream()
                .map(ChunkHit::getJobId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (jobIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Job> jobMap = new HashMap<>();
        for (Job job : jobMapper.selectBatchIds(jobIds)) {
            jobMap.put(job.getId(), job);
        }
        List<ChunkHit> kept = new ArrayList<>(hits.size());
        for (ChunkHit hit : hits) {
            if (criteria.matches(jobMap.get(hit.getJobId()))) {
                kept.add(hit);
            }
        }
        return kept;
    }

    /**
     * 丢弃「职位已下架 / 已软删」的命中。
     *
     * <p>知识库同步是每天一次，管理员操作后文档可能仍处于启用状态；
     * 引用前按 {@code job} 表现状再判一次，避免助手继续推荐已经下架的岗位。
     * 非职位来源（{@code jobId == null}）原样保留。
     *
     * @param hits 候选命中
     * @return 仍然在架的命中
     */
    List<ChunkHit> dropClosedJobs(List<ChunkHit> hits) {
        Set<Long> ids = hits.stream()
                .map(ChunkHit::getJobId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return hits;
        }
        Map<Long, Job> jobMap = new HashMap<>();
        for (Job job : jobMapper.selectBatchIds(ids)) {
            jobMap.put(job.getId(), job);
        }
        List<ChunkHit> kept = new ArrayList<>(hits.size());
        for (ChunkHit hit : hits) {
            if (hit.getJobId() == null) {
                kept.add(hit);
                continue;
            }
            Job job = jobMap.get(hit.getJobId());
            boolean online = job != null && job.getStatus() != null && job.getStatus() == 1
                    && (job.getDeleted() == null || job.getDeleted() == 0);
            if (online) {
                kept.add(hit);
            }
        }
        if (kept.size() != hits.size()) {
            log.info("[retrieve] 过滤已下架/已删除职位命中 {} 条", hits.size() - kept.size());
        }
        return kept;
    }

    /**
     * 把向量 id 解析成分块主键。非数字 id 直接丢弃——
     * 换了索引实现或写入了脏数据时，宁可少一条，也不能让整个请求 500。
     *
     * @param id 向量库文档 id
     * @return 分块ID，无法解析时返回 null
     */
    private Long parseId(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException e) {
            log.warn("[retrieve] 忽略非数字向量 id：{}", id);
            return null;
        }
    }
}
