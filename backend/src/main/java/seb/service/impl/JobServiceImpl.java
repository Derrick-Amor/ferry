package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.dto.JobApplyDTO;
import seb.dto.JobQuery;
import seb.entity.Apply;
import seb.entity.Job;
import seb.entity.JobApply;
import seb.entity.JobCollect;
import seb.entity.Resume;
import seb.entity.User;
import seb.mapper.ApplyMapper;
import seb.mapper.JobApplyMapper;
import seb.mapper.JobCollectMapper;
import seb.mapper.JobMapper;
import seb.mapper.ResumeMapper;
import seb.mapper.UserMapper;
import seb.service.JobService;
import seb.vo.JobApplicantVO;
import seb.vo.JobApplicationVO;
import seb.vo.JobVO;

import jakarta.annotation.Resource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link JobService} 的实现。
 */
@Service
public class JobServiceImpl extends ServiceImpl<JobMapper, Job> implements JobService {

    /** 列表缓存的命名空间，与课程分开，互不牵连 */
    private static final String CACHE_NS = "job";

    @Resource private ListCache listCache;

    @Resource private JobCollectMapper jobCollectMapper;
    @Resource private JobApplyMapper jobApplyMapper;
    @Resource private ApplyMapper applyMapper;
    @Resource private UserMapper userMapper;
    @Resource private ResumeMapper resumeMapper;

    @Override
    public PageResult<JobVO> pageQuery(JobQuery query) {
        // 与课程列表同一套策略：list 与 total 一起缓存，理由见 ListCache 类注释
        String fingerprint = listCache.fingerprint(query);
        PageResult<JobVO> cached = listCache.get(CACHE_NS, fingerprint, JobVO.class);
        if (cached != null) {
            return cached;
        }

        LambdaQueryWrapper<Job> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Job::getStatus, 1);
        // V4 起 job 支持软删：只改 status 不够，管理员删除后 status 仍是 1，
        // 不筛 deleted 会让已删除职位继续出现在公开列表里（与课程列表口径对齐）
        wrapper.eq(Job::getDeleted, 0);
        if (StrUtil.isNotBlank(query.getJobCategory())) wrapper.eq(Job::getJobCategory, query.getJobCategory());
        if (StrUtil.isNotBlank(query.getKeyword())) {
            wrapper.and(w -> w.like(Job::getJobName, query.getKeyword())
                    .or().like(Job::getCompanyName, query.getKeyword()));
        }
        wrapper.orderByDesc(Job::getListTime);
        Page<Job> page = this.page(new Page<>(query.getPage(), query.getSize()), wrapper);
        PageResult<JobVO> result = new PageResult<>(
                page.getRecords().stream().map(JobVO::of).toList(), page.getTotal());
        listCache.put(CACHE_NS, fingerprint, result);
        return result;
    }

    @Override
    public JobVO detail(Long id, Long userId) {
        Job job = this.getById(id);
        if (job == null || job.getStatus() != 1 || isDeleted(job)) {
            throw new BusinessException("职位不存在或已下架");
        }
        JobVO vo = JobVO.of(job);
        // 收藏按钮的初始状态。未登录时不查库，直接保持 false。
        Long count = userId == null ? null : jobCollectMapper.selectCount(
                new LambdaQueryWrapper<JobCollect>()
                        .eq(JobCollect::getUserId, userId)
                        .eq(JobCollect::getJobId, id));
        vo.setCollected(count != null && count > 0);
        return vo;
    }

    /**
     * 收藏 / 取消收藏（切换式），同时维护 {@code job.collect_count}。
     *
     * <p>两个分支都是「先动 job_collect、再动 job.collect_count」，跨两张表，
     * 所以必须在一个事务里：只删收藏不改计数会让卡片上的收藏数永久偏大，
     * 只改计数不删收藏会让用户点第二次仍然显示已收藏。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void collect(Long userId, Long jobId) {
        // 先确认职位真的存在：不校验的话随便传个 id 也能往 job_collect 写进去，
        // 收藏表会攒下一批指向不存在职位的脏行（"我的收藏"里查不到，也没人清得掉）。
        Job job = this.getById(jobId);
        if (job == null || isDeleted(job)) throw new BusinessException("职位不存在");
        JobCollect exist = jobCollectMapper.selectOne(
                new LambdaQueryWrapper<JobCollect>()
                        .eq(JobCollect::getUserId, userId)
                        .eq(JobCollect::getJobId, jobId));
        if (exist != null) {
            jobCollectMapper.deleteById(exist.getId());
            // 数据库侧自减并兜住下溢，见 JobMapper#decreaseCollectCount
            baseMapper.decreaseCollectCount(jobId);
        } else {
            JobCollect c = new JobCollect();
            c.setUserId(userId);
            c.setJobId(jobId);
            jobCollectMapper.insert(c);
            baseMapper.increaseCollectCount(jobId);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void apply(Long userId, Long jobId, Long resumeId) {
        Job job = this.getById(jobId);
        if (job == null || job.getStatus() != 1 || isDeleted(job)) {
            throw new BusinessException("职位不存在或已下架");
        }
        // 同一用户对同一职位只投一次。这里刻意用「先查再插」而不是给 job_apply 加唯一键：
        // 业务上「被拒后重新投递」可能还要放开，唯一键会把这条路彻底堵死。
        Long dup = jobApplyMapper.selectCount(new LambdaQueryWrapper<JobApply>()
                .eq(JobApply::getUserId, userId)
                .eq(JobApply::getJobId, jobId));
        if (dup != null && dup > 0) throw new BusinessException("您已投递过该职位");
        JobApply ja = new JobApply();
        ja.setUserId(userId);
        ja.setJobId(jobId);
        ja.setResumeId(resumeId);
        ja.setStatus(0);
        ja.setApplyTime(LocalDateTime.now());
        jobApplyMapper.insert(ja);
        // 数据库侧自增，不做「查出来 +1 再整行回写」：见 JobMapper#increaseApplyCount
        baseMapper.increaseApplyCount(jobId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyList(Long userId, JobApplyDTO dto) {
        Job job = new Job();
        job.setJobName(dto.getJobName());
        job.setCompanyId(dto.getCompanyId());
        job.setCompanyName(dto.getCompanyName());
        // 发布职位的人就是发布者，下架申请据此校验归属，见 offline
        job.setPublisherId(userId);
        job.setJobCategory(dto.getJobCategory());
        job.setSalaryMin(dto.getSalaryMin());
        job.setSalaryMax(dto.getSalaryMax());
        job.setCity(dto.getCity());
        job.setEducation(dto.getEducation());
        job.setExperience(dto.getExperience());
        job.setDescription(mergeDescription(dto.getDescription(), dto.getDuties()));
        job.setApplyCount(0);
        job.setCollectCount(0);
        job.setStatus(0);
        this.save(job);

        Apply apply = new Apply();
        apply.setApplyType(2);
        apply.setTargetId(job.getId());
        apply.setApplicantId(userId);
        apply.setReason(dto.getReason());
        apply.setStatus(0);
        applyMapper.insert(apply);
    }

    /**
     * 职位归属校验：只有发布者能看候选人 / 改候选人状态 / 申请下架。
     *
     * <p>以 {@code job.publisher_id} 为准；它为 NULL 的历史职位退回「有 apply_type=2 的
     * 发布申请记录」判定（V2 之前 job 没有发布者列）。两种口径都判不出就拒绝。
     *
     * @param userId       当前用户
     * @param jobId        职位ID
     * @param denyMessage  越权文案（不同接口对用户说不同的话）
     * @return 职位实体（非 null）
     */
    private Job requireOwnedJob(Long userId, Long jobId, String denyMessage) {
        Job job = this.getById(jobId);
        if (job == null) throw new BusinessException("职位不存在");
        if (job.getPublisherId() != null) {
            if (!job.getPublisherId().equals(userId)) throw new BusinessException(denyMessage);
            return job;
        }
        Long cnt = applyMapper.selectCount(new LambdaQueryWrapper<Apply>()
                .eq(Apply::getApplyType, 2)
                .eq(Apply::getApplicantId, userId)
                .eq(Apply::getTargetId, jobId));
        if (cnt == null || cnt == 0) throw new BusinessException(denyMessage);
        return job;
    }

    /** V4 软删标记：职位被管理员删除后 status 仍是 1，所有「对外开放」的读路径都要显式判这一列。 */
    private boolean isDeleted(Job job) {
        return job != null && job.getDeleted() != null && job.getDeleted() == 1;
    }

    /**
     * 把结构化的岗位职责拼进职位描述文本，供前端直接渲染。
     *
     * @param description 原始描述
     * @param duties      职责条目
     * @return 合并后的描述文本
     */
    private String mergeDescription(String description, List<String> duties) {
        StringBuilder sb = new StringBuilder();
        if (StrUtil.isNotBlank(description)) sb.append(description);
        if (duties != null) {
            for (String d : duties) {
                if (StrUtil.isBlank(d)) continue;
                if (sb.length() > 0) sb.append("\n");
                sb.append("• ").append(d);
            }
        }
        return sb.toString();
    }

    @Override
    public List<JobVO> myCollections(Long userId) {
        List<JobCollect> collects = jobCollectMapper.selectList(
                new LambdaQueryWrapper<JobCollect>()
                        .eq(JobCollect::getUserId, userId)
                        .orderByDesc(JobCollect::getCreateTime));
        if (collects == null || collects.isEmpty()) return new ArrayList<>();
        // 保留「最近收藏在前」的顺序：listByIds 出来的是主键序，得按收藏顺序重排
        List<Long> jobIds = collects.stream().map(JobCollect::getJobId).toList();
        Map<Long, JobVO> byId = this.listByIds(jobIds).stream()
                .filter(j -> !isDeleted(j))
                .map(JobVO::of)
                .collect(Collectors.toMap(JobVO::getId, v -> v));
        List<JobVO> result = new ArrayList<>();
        for (Long id : jobIds) {
            JobVO vo = byId.get(id);
            if (vo != null) result.add(vo);
        }
        return result;
    }

    @Override
    public List<JobVO> myJobs(Long userId) {
        List<Apply> applies = applyMapper.selectList(
                new LambdaQueryWrapper<Apply>()
                        .eq(Apply::getApplyType, 2)
                        .eq(Apply::getApplicantId, userId));
        if (applies == null || applies.isEmpty()) return new ArrayList<>();
        List<Long> jobIds = applies.stream().map(Apply::getTargetId)
                .distinct().collect(Collectors.toList());
        return this.listByIds(jobIds).stream().map(JobVO::of).toList();
    }

    @Override
    public List<JobApplicantVO> myApplicants(Long userId, Long jobId) {
        // 归属判定以 publisher_id 为准（V2 起回填）；历史无 publisher 的职位退回
        // 「有发布申请记录」判定。只查 apply 行会误伤种子职位（V1 直接插 job、没有 apply），
        // 表现为企业账号打不开自己 50 条岗位里除 1 条以外的候选人列表。
        Job job = requireOwnedJob(userId, jobId, "无权查看该职位");

        List<JobApply> applies = jobApplyMapper.selectList(
                new LambdaQueryWrapper<JobApply>()
                        .eq(JobApply::getJobId, jobId)
                        .orderByDesc(JobApply::getApplyTime));
        // 职位只查一次（本方法只服务一个 jobId），不放进循环——
        // 这个循环里的 userMapper/resumeMapper 已经是既有的 N+1（HANDOFF §7.13 明确记为刻意没改），
        // 不要顺手把那段重构掉，B1 只补这一处「批量」。
        boolean jobClosed = job.getStatus() == null || job.getStatus() != 1 || isDeleted(job);
        List<JobApplicantVO> result = new ArrayList<>();
        for (JobApply ja : applies) {
            JobApplicantVO vo = new JobApplicantVO();
            vo.setApplyId(ja.getId());
            vo.setUserId(ja.getUserId());
            vo.setJobClosed(jobClosed);
            User u = userMapper.selectById(ja.getUserId());
            vo.setNickname(u != null ? u.getNickname() : null);
            vo.setPhone(u != null ? u.getPhone() : null);
            vo.setEmail(u != null ? u.getEmail() : null);
            vo.setApplyStatus(ja.getStatus());
            vo.setApplyTime(ja.getApplyTime());
            if (ja.getResumeId() != null) {
                Resume r = resumeMapper.selectById(ja.getResumeId());
                // 只写非空值：VO 上这两个字段是 NON_NULL，null 就不会输出键
                vo.setResumeFileName(r != null ? r.getFileName() : null);
                vo.setResumeFileUrl(r != null ? r.getFileUrl() : null);
            }
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<JobApplicationVO> myApplications(Long userId) {
        List<JobApply> applies = jobApplyMapper.selectList(
                new LambdaQueryWrapper<JobApply>()
                        .eq(JobApply::getUserId, userId)
                        .orderByDesc(JobApply::getApplyTime));
        List<JobApplicationVO> result = new ArrayList<>();
        if (applies.isEmpty()) return result;

        // 一次批量取职位，不在循环里 selectById：投递记录条数会随使用增长，
        // 循环查就是 N+1。
        Set<Long> jobIds = applies.stream()
                .map(JobApply::getJobId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Job> jobMap = jobIds.isEmpty()
                ? Map.of()
                : this.listByIds(jobIds).stream().collect(Collectors.toMap(Job::getId, j -> j));

        for (JobApply ja : applies) {
            Job job = jobMap.get(ja.getJobId());
            JobApplicationVO vo = new JobApplicationVO();
            vo.setApplyId(ja.getId());
            vo.setApplyStatus(ja.getStatus());
            vo.setApplyTime(ja.getApplyTime());
            // 岗位已下架/删除时保持 null，由 VO 的 NON_NULL 让这些键不出现
            if (job != null) {
                vo.setJobId(job.getId());
                vo.setJobName(job.getJobName());
                vo.setCompanyName(job.getCompanyName());
                vo.setJobCategory(job.getJobCategory());
                vo.setSalaryMin(job.getSalaryMin());
                vo.setSalaryMax(job.getSalaryMax());
                vo.setCity(job.getCity());
                vo.setJobStatus(job.getStatus());
                vo.setJobDeleted(isDeleted(job));
            } else {
                vo.setJobDeleted(Boolean.TRUE);
            }
            // 一个布尔量把「职位没了」和「职位还在但已下架/已删除」合起来告诉前端：
            // 学生看到的是同一件事——这个岗位不再招人，别再等了。
            vo.setClosed(job == null || job.getStatus() == null || job.getStatus() != 1 || isDeleted(job));
            result.add(vo);
        }
        return result;
    }

    @Override
    public void updateApplicantStatus(Long userId, Long applyId, Integer status) {
        JobApply ja = jobApplyMapper.selectById(applyId);
        if (ja == null) throw new BusinessException("投递记录不存在");
        // 注意顺序：归属校验必须在职位状态校验之前，否则任意登录用户只要拿一个
        // applyId 就能从报错文案里探出「这个职位是否已下架」，把别人的经营信息公开出去。
        Job job = requireOwnedJob(userId, ja.getJobId(), "无权操作该投递");
        // 状态取值范围先挡一道。chk_job_apply_status 只收 0~4，不在这里拦就会落到
        // 数据库约束上，变成一个语义含混的「数据校验失败」，调用方看不出是自己传错了。
        if (status == null || status < 0 || status > 4) {
            throw new BusinessException("无效的投递状态");
        }
        // 职位下架（status != 1）或软删后不能再改候选人状态：下架意味着这个岗位不再招人，
        // 继续把「已投递」改成「已录用」会让学生收到一条根本不存在的录用通知。
        // 改动前这里只校验发布者归属、完全不看 job.status，是 E-1 的成因；软删列同样要判。
        if (job.getStatus() == null || job.getStatus() != 1 || isDeleted(job)) {
            throw new BusinessException("职位已下架，无法变更候选人状态");
        }
        ja.setStatus(status);
        jobApplyMapper.updateById(ja);
    }

    @Override
    public void offline(Long userId, Long jobId, String reason) {
        Job job = this.getById(jobId);
        if (job == null) throw new BusinessException("职位不存在");
        // 归属校验：没这一步，任意登录用户都能对别人的职位挂一条待审下架申请，
        // 管理员在待审队列里看到的就是伪造来源的申请。
        if (job.getPublisherId() == null || !job.getPublisherId().equals(userId)) {
            throw new BusinessException("无权操作该职位");
        }
        Apply apply = new Apply();
        apply.setApplyType(4);
        apply.setTargetId(jobId);
        apply.setApplicantId(userId);
        apply.setReason(reason);
        apply.setStatus(0);
        applyMapper.insert(apply);
    }
}
