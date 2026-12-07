package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.hutool.core.util.StrUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.vo.ApplyVO;
import seb.vo.CourseChangeVO;
import seb.vo.CourseVO;
import seb.dto.AuditDTO;
import seb.dto.CourseApplyDTO;
import seb.entity.Apply;
import seb.entity.Course;
import seb.entity.Job;
import seb.mapper.ApplyMapper;
import seb.mapper.CourseMapper;
import seb.mapper.JobMapper;
import seb.service.ApplyService;
import seb.service.CourseService;
import seb.service.NoticeService;

import jakarta.annotation.Resource;

import java.time.LocalDateTime;

/**
 * {@link ApplyService} 的实现。
 */
@Service
public class ApplyServiceImpl extends ServiceImpl<ApplyMapper, Apply> implements ApplyService {

    @Resource private ListCache listCache;
    @Resource private CourseMapper courseMapper;
    @Resource private JobMapper jobMapper;
    @Resource private NoticeService noticeService;
    @Resource private CourseService courseService;
    @Resource private ObjectMapper objectMapper;

    @Override
    public PageResult<ApplyVO> myList(Long userId, long page, long size) {
        Page<Apply> p = this.page(new Page<>(page, size),
                new LambdaQueryWrapper<Apply>()
                        .eq(Apply::getApplicantId, userId)
                        .orderByDesc(Apply::getCreateTime));
        return new PageResult<>(p.getRecords().stream().map(ApplyVO::of).toList(), p.getTotal());
    }

    @Override
    public PageResult<ApplyVO> pendingList(long page, long size) {
        Page<Apply> p = this.page(new Page<>(page, size),
                new LambdaQueryWrapper<Apply>()
                        .eq(Apply::getStatus, 0)
                        .orderByAsc(Apply::getCreateTime));
        return new PageResult<>(p.getRecords().stream().map(ApplyVO::of).toList(), p.getTotal());
    }

    @Override
    public PageResult<ApplyVO> auditedList(Integer status, long page, long size) {
        LambdaQueryWrapper<Apply> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(Apply::getStatus, status);
        } else {
            wrapper.in(Apply::getStatus, 1, 2);
        }
        wrapper.orderByDesc(Apply::getAuditTime);
        Page<Apply> p = this.page(new Page<>(page, size), wrapper);
        return new PageResult<>(p.getRecords().stream().map(ApplyVO::of).toList(), p.getTotal());
    }

    /**
     * 审核：改 apply 记录 + 联动改 course / job 的上下架状态。
     * 两者必须同生共死，否则会出现「申请已通过但课程仍处于待审核」的错位状态。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void audit(AuditDTO dto) {
        Apply apply = this.getById(dto.getId());
        if (apply == null) throw new BusinessException("申请不存在");
        if (apply.getStatus() != 0) throw new BusinessException("该申请已处理");

        // 原子占位：两个管理员同时点审核时，只有第一个能把 status 从 0 改走。
        // 先 getById 再 updateById 的写法两边都能通过 status=0 校验，批准/驳回会互相覆盖。
        boolean pass = Boolean.TRUE.equals(dto.getPass());
        String auditComment = dto.getAuditComment();
        // D1 防御：课程已软删时，内容修改申请不允许通过——通过分支会把课程 status 置 1，
        // 等于复活一门已被移出平台的课程。软删侧已有 CAS 驳回，这里兜住
        // 「删除与审核并发」「pending_apply_id 丢失的孤儿申请」两种情况。
        if (apply.getApplyType() == 5 && pass) {
            Course target = courseMapper.selectById(apply.getTargetId());
            if (target == null) throw new BusinessException("课程不存在");
            if (target.getDeleted() != null && target.getDeleted() == 1) {
                pass = false;
                auditComment = "课程已被删除，修改申请自动驳回";
            }
        }
        int claimed = this.baseMapper.update(null,
                new LambdaUpdateWrapper<Apply>()
                        .eq(Apply::getId, apply.getId())
                        .eq(Apply::getStatus, 0)
                        .set(Apply::getStatus, pass ? 1 : 2)
                        .set(Apply::getAuditorId, UserContext.getUserId())
                        .set(Apply::getAuditComment, auditComment)
                        .set(Apply::getAuditTime, LocalDateTime.now()));
        if (claimed != 1) throw new BusinessException("该申请已处理");

        String targetName = null;
        String bizType = null;
        String objType = null;
        String action = null;
        if (apply.getApplyType() == 1) {
            Course c = new Course();
            c.setId(apply.getTargetId());
            c.setStatus(pass ? 1 : 3);
            if (pass) c.setListTime(LocalDateTime.now());
            courseMapper.updateById(c);
            Course saved = courseMapper.selectById(apply.getTargetId());
            targetName = saved != null ? saved.getCourseName() : null;
            bizType = "course";
            objType = "课程";
            action = "上架";
        } else if (apply.getApplyType() == 2) {
            Job j = new Job();
            j.setId(apply.getTargetId());
            j.setStatus(pass ? 1 : 3);
            if (pass) j.setListTime(LocalDateTime.now());
            jobMapper.updateById(j);
            Job saved = jobMapper.selectById(apply.getTargetId());
            targetName = saved != null ? saved.getJobName() : null;
            bizType = "job";
            objType = "职位";
            action = "上架";
        } else if (apply.getApplyType() == 3) {
            Course c = new Course();
            c.setId(apply.getTargetId());
            c.setStatus(pass ? 2 : 1);
            courseMapper.updateById(c);
            Course saved = courseMapper.selectById(apply.getTargetId());
            targetName = saved != null ? saved.getCourseName() : null;
            bizType = "course";
            objType = "课程";
            action = "下架";
        } else if (apply.getApplyType() == 4) {
            Job j = new Job();
            j.setId(apply.getTargetId());
            j.setStatus(pass ? 2 : 1);
            jobMapper.updateById(j);
            Job saved = jobMapper.selectById(apply.getTargetId());
            targetName = saved != null ? saved.getJobName() : null;
            bizType = "job";
            objType = "职位";
            action = "下架";
        } else if (apply.getApplyType() == 5) {
            // V8：课程内容修改。通过才把快照写回线上；驳回只清 pending，线上保持原样。
            Course saved = courseMapper.selectById(apply.getTargetId());
            if (saved == null) throw new BusinessException("课程不存在");
            if (pass) {
                // 只写回内容：上下架状态属于「下架/上架」这两条独立申请，
                // 内容修改审核通过时把 status 置 1，会覆盖管理员在此期间做出的下架决定。
                courseService.applyPendingChange(saved.getId());
                Course refreshed = courseMapper.selectById(saved.getId());
                targetName = refreshed != null ? refreshed.getCourseName() : saved.getCourseName();
            } else {
                courseService.clearPendingChange(saved.getId());
                targetName = saved.getCourseName();
            }
            bizType = "course";
            objType = "课程";
            action = "内容修改";
        }

        // N3：审核结果必须通知申请人。内容含对象名 + 结论 + 驳回意见（如有）。
        // 通知发在事务内：审核成功但通知丢失，用户会以为申请石沉大海。
        if (apply.getApplicantId() != null && objType != null) {
            String title = pass ? "申请已通过" : "申请被驳回";
            String base = "你的" + objType + (targetName != null ? "《" + targetName + "》" : "")
                    + action + "申请";
            String content = pass
                    ? base + "已通过。"
                    : base + "被驳回。" + (auditComment != null && !auditComment.isBlank()
                    ? "驳回意见：" + auditComment : "");
            noticeService.send(apply.getApplicantId(),
                    pass ? "apply_approved" : "apply_rejected",
                    title, content, bizType, apply.getTargetId());
        }

        // 审核是唯一会改变「列表里能看见什么」的写入：四种 applyType 分别对应
        // 课程/岗位的上架与下架。缓存按命名空间整体失效，不做精细驱逐——
        // 这里只 INCR 一个版本号，与有多少条缓存无关。
        // 若事务随后回滚，版本号已经 +1，结果只是缓存空跑一次，不会留下错数据。
        listCache.invalidate("course");
        listCache.invalidate("job");
    }

    @Override
    public CourseChangeVO courseChange(Long applyId) {
        Apply apply = this.getById(applyId);
        if (apply == null || apply.getApplyType() == null || apply.getApplyType() != 5) {
            throw new BusinessException("课程修改申请不存在");
        }
        Course course = courseMapper.selectById(apply.getTargetId());
        CourseChangeVO vo = new CourseChangeVO();
        vo.setApplyId(apply.getId());
        vo.setStatus(apply.getStatus());
        vo.setReason(apply.getReason());
        vo.setAuditComment(apply.getAuditComment());
        if (course != null) {
            vo.setCurrent(CourseVO.of(course));
            String payload = courseMapper.selectPendingPayload(course.getId());
            if (StrUtil.isNotBlank(payload)) {
                try {
                    vo.setProposed(objectMapper.readValue(payload, CourseApplyDTO.class));
                } catch (JsonProcessingException e) {
                    // 快照坏了不抛 500：返回 null，管理员会看到「内容快照不可用」而不是页面崩掉
                }
            }
        }
        return vo;
    }
}
