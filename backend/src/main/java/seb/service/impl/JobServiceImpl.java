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
        if (job == null || job.getStatus() != 1) throw new BusinessException("职位不存在或已下架");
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
        if (job == null) throw new BusinessException("职位不存在");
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
        if (job == null || job.getStatus() != 1) throw new BusinessException("职位不存在或已下架");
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
        Long cnt = applyMapper.selectCount(
                new LambdaQueryWrapper<Apply>()
                        .eq(Apply::getApplyType, 2)
                        .eq(Apply::getApplicantId, userId)
                        .eq(Apply::getTargetId, jobId));
        if (cnt == null || cnt == 0) throw new BusinessException("无权查看该职位");

        List<JobApply> applies = jobApplyMapper.selectList(
                new LambdaQueryWrapper<JobApply>()
                        .eq(JobApply::getJobId, jobId)
                        .orderByDesc(JobApply::getApplyTime));
        List<JobApplicantVO> result = new ArrayList<>();
        for (JobApply ja : applies) {
            JobApplicantVO vo = new JobApplicantVO();
            vo.setApplyId(ja.getId());
            vo.setUserId(ja.getUserId());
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
        for (JobApply ja : applies) {
            Job job = this.getById(ja.getJobId());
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
            }
            result.add(vo);
        }
        return result;
    }

    @Override
    public void updateApplicantStatus(Long userId, Long applyId, Integer status) {
        JobApply ja = jobApplyMapper.selectById(applyId);
        if (ja == null) throw new BusinessException("投递记录不存在");
        Long cnt = applyMapper.selectCount(
                new LambdaQueryWrapper<Apply>()
                        .eq(Apply::getApplyType, 2)
                        .eq(Apply::getApplicantId, userId)
                        .eq(Apply::getTargetId, ja.getJobId()));
        if (cnt == null || cnt == 0) throw new BusinessException("无权操作该投递");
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
