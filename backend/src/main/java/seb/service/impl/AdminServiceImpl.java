package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.entity.Apply;
import seb.entity.Course;
import seb.entity.Job;
import seb.entity.JobApply;
import seb.entity.OrderItem;
import seb.entity.Orders;
import seb.entity.User;
import seb.entity.UserCourse;
import seb.mapper.ApplyMapper;
import seb.mapper.CourseMapper;
import seb.mapper.JobApplyMapper;
import seb.mapper.JobMapper;
import seb.mapper.OrderItemMapper;
import seb.mapper.OrdersMapper;
import seb.mapper.UserCourseMapper;
import seb.mapper.UserMapper;
import seb.service.AdminService;
import seb.service.EnrollmentService;
import seb.service.NoticeService;
import seb.vo.CourseVO;
import seb.vo.JobVO;
import seb.vo.OrderDetailVO;
import seb.vo.OrderItemVO;
import seb.vo.OrderVO;
import seb.vo.UserVO;

import jakarta.annotation.Resource;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * {@link AdminService} 的实现。
 *
 * <p>本类只做跨表查询与状态变更，不持有单一实体的通用 CRUD 能力，
 * 因此直接注入 Mapper，不继承 MyBatis-Plus 的 ServiceImpl。
 */
@Service
public class AdminServiceImpl implements AdminService {

    @Resource private UserMapper userMapper;
    @Resource private OrdersMapper ordersMapper;
    @Resource private OrderItemMapper orderItemMapper;
    @Resource private CourseMapper courseMapper;
    @Resource private ListCache listCache;
    @Resource private JobMapper jobMapper;
    @Resource private ApplyMapper applyMapper;
    @Resource private UserCourseMapper userCourseMapper;
    @Resource private JobApplyMapper jobApplyMapper;
    @Resource private NoticeService noticeService;
    @Resource private EnrollmentService enrollmentService;

    @Override
    public PageResult<UserVO> userList(String keyword, Integer role, Integer status, long page, long size) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        if (StrUtil.isNotBlank(keyword)) {
            wrapper.and(w -> w.like(User::getUsername, keyword).or().like(User::getNickname, keyword));
        }
        if (role != null) wrapper.eq(User::getRole, role);
        if (status != null) wrapper.eq(User::getStatus, status);
        wrapper.orderByDesc(User::getCreateTime);
        Page<User> p = userMapper.selectPage(new Page<>(page, size), wrapper);
        // 出参必须脱敏：直接用 PageResult.of(p) 会把每行用户的 password 密文一起返回
        List<UserVO> list = p.getRecords().stream().map(UserVO::from).collect(Collectors.toList());
        return new PageResult<>(list, p.getTotal());
    }

    @Override
    public void userStatus(Long id, Integer status) {
        User user = userMapper.selectById(id);
        if (user == null) throw new BusinessException("用户不存在");
        user.setStatus(status);
        userMapper.updateById(user);
    }

    @Override
    public PageResult<OrderVO> orderList(Integer status, String keyword, long page, long size) {
        LambdaQueryWrapper<Orders> wrapper = new LambdaQueryWrapper<>();
        if (status != null) wrapper.eq(Orders::getStatus, status);
        if (StrUtil.isNotBlank(keyword)) wrapper.like(Orders::getOrderNo, keyword);
        wrapper.orderByDesc(Orders::getCreateTime);
        Page<Orders> p = ordersMapper.selectPage(new Page<>(page, size), wrapper);
        return new PageResult<>(p.getRecords().stream().map(OrderVO::of).toList(), p.getTotal());
    }

    @Override
    public OrderDetailVO orderDetail(Long id) {
        Orders order = ordersMapper.selectById(id);
        if (order == null) throw new BusinessException("订单不存在");
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, id));
        OrderDetailVO vo = new OrderDetailVO();
        vo.setOrder(OrderVO.of(order));
        vo.setItems(items.stream().map(OrderItemVO::of).toList());
        return vo;
    }

    /**
     * {@inheritDoc}
     *
     * <p>下架（status=2）走 {@link #offlineCourse}：必须带理由、写 apply 流水、发通知。
     * 上架（status=1）只改状态并失效缓存。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void courseStatus(Long id, Integer status, String reason) {
        Course course = courseMapper.selectById(id);
        // 校验顺序：先查实体存在（TC_admin_018 用 999999 断言「课程不存在」），
        // 再校验理由，最后执行。顺序反了，不存在的 id 会先报「下架必须填写理由」。
        if (course == null) throw new BusinessException("课程不存在");
        if (status != null && status == 2) {
            offlineCourseInternal(course, reason);
            return;
        }
        course.setStatus(status);
        if (status != null && status == 1) course.setListTime(LocalDateTime.now());
        courseMapper.updateById(course);
        // 公开列表走 60 秒 TTL 缓存；上下架不改版本号的话，刚下架的课还会在列表里
        // 挂一分钟，A-A2-1「删除后列表不含该课」会偶发红（重跑又绿，最难查的那种 flaky）。
        listCache.invalidate("course");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void jobStatus(Long id, Integer status, String reason) {
        Job job = jobMapper.selectById(id);
        if (job == null) throw new BusinessException("职位不存在");
        if (status != null && status == 2) {
            offlineJobInternal(job, reason);
            return;
        }
        job.setStatus(status);
        if (status != null && status == 1) job.setListTime(LocalDateTime.now());
        jobMapper.updateById(job);
        listCache.invalidate("job");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void offlineCourse(Long id, String reason) {
        Course course = courseMapper.selectById(id);
        if (course == null) throw new BusinessException("课程不存在");
        offlineCourseInternal(course, reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void offlineJob(Long id, String reason) {
        Job job = jobMapper.selectById(id);
        if (job == null) throw new BusinessException("职位不存在");
        offlineJobInternal(job, reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteCourse(Long id, String reason) {
        Course course = courseMapper.selectById(id);
        if (course == null) throw new BusinessException("课程不存在");
        String cleanReason = requireReason(reason, "删除必须填写理由");
        // 幂等：连续两次 DELETE 都返回成功（A-A2-4），不报 404/500
        if (course.getDeleted() != null && course.getDeleted() == 1) return;

        course.setDeleted(1);
        courseMapper.updateById(course);

        // D1：软删时把「待审的内容修改」一并驳回并清掉快照。
        // 不清理的话，管理员在「待审核」里仍能通过它——通过分支会把课程 status 置 1，
        // 等于让一门已移出平台的课程重新上架，而且内容被一份没人再核对过的快照覆盖。
        // 驳回用 CAS（status=0 → 2），与管理员并发审核时只有一方能成功。
        if (course.getPendingApplyId() != null) {
            Apply pending = applyMapper.selectById(course.getPendingApplyId());
            if (pending != null && pending.getStatus() != null && pending.getStatus() == 0) {
                int rejected = applyMapper.update(null, new LambdaUpdateWrapper<Apply>()
                        .eq(Apply::getId, pending.getId())
                        .eq(Apply::getStatus, 0)
                        .set(Apply::getStatus, 2)
                        .set(Apply::getAuditorId, UserContext.getUserId())
                        .set(Apply::getAuditComment, "课程已被删除，修改申请自动驳回")
                        .set(Apply::getAuditTime, LocalDateTime.now()));
                if (rejected == 1) {
                    noticeService.send(course.getTeacherId(), "apply_rejected", "申请被驳回",
                            "你的课程《" + course.getCourseName()
                                    + "》的内容修改申请已被驳回：课程已被管理员删除。",
                            "course", id);
                }
            }
            // updateById 会忽略 null，pending 字段必须用 UpdateWrapper 显式清
            courseMapper.update(null, new LambdaUpdateWrapper<Course>()
                    .eq(Course::getId, id)
                    .set(Course::getPendingPayload, null)
                    .set(Course::getPendingApplyId, null));
        }

        noticeService.send(course.getTeacherId(), "course_deleted", "课程已被删除",
                "你的课程《" + course.getCourseName() + "》已被管理员从平台移除。理由：" + cleanReason,
                "course", id);

        // N4：给每个已购学员发一条「课程已停开，学习记录保留」。
        // 已购学员的真相源是 user_course，不是订单——免费开通/管理员授予的人也该收到。
        List<UserCourse> buyers = userCourseMapper.selectList(new LambdaQueryWrapper<UserCourse>()
                .eq(UserCourse::getCourseId, id)
                .eq(UserCourse::getDeleted, 0));
        if (buyers != null && !buyers.isEmpty()) {
            List<Long> userIds = buyers.stream().map(UserCourse::getUserId).distinct().toList();
            noticeService.sendBatch(userIds, "course_closed", "课程已停开",
                    "你学习的课程《" + course.getCourseName() + "》已停开，你的学习记录已保留。",
                    "course", id);
        }
        listCache.invalidate("course");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteJob(Long id, String reason) {
        Job job = jobMapper.selectById(id);
        if (job == null) throw new BusinessException("职位不存在");
        String cleanReason = requireReason(reason, "删除必须填写理由");
        if (job.getDeleted() != null && job.getDeleted() == 1) return;

        job.setDeleted(1);
        jobMapper.updateById(job);

        noticeService.send(job.getPublisherId(), "job_deleted", "职位已被删除",
                "你发布的职位《" + job.getJobName() + "》已被管理员从平台移除。理由：" + cleanReason,
                "job", id);

        // N5：给每个投递过的学员发一条。按岗位状态/软删取值，不用「已关闭」这个词。
        List<JobApply> applies = jobApplyMapper.selectList(new LambdaQueryWrapper<JobApply>()
                .eq(JobApply::getJobId, id));
        if (applies != null && !applies.isEmpty()) {
            List<Long> userIds = applies.stream().map(JobApply::getUserId).distinct().toList();
            noticeService.sendBatch(userIds, "job_closed", "职位已删除",
                    "你投递的职位《" + job.getJobName() + "》（" + nvl(job.getCompanyName()) + "）已删除。",
                    "job", id);
        }
        listCache.invalidate("job");
    }

    @Override
    public void restoreCourse(Long id) {
        Course course = courseMapper.selectById(id);
        if (course == null) throw new BusinessException("课程不存在");
        if (course.getDeleted() == null || course.getDeleted() == 0) return;
        course.setDeleted(0);
        courseMapper.updateById(course);
        listCache.invalidate("course");
    }

    @Override
    public void restoreJob(Long id) {
        Job job = jobMapper.selectById(id);
        if (job == null) throw new BusinessException("职位不存在");
        if (job.getDeleted() == null || job.getDeleted() == 0) return;
        job.setDeleted(0);
        jobMapper.updateById(job);
        listCache.invalidate("job");
    }

    @Override
    public int recountEnrollCount(Long courseId) {
        return courseId == null
                ? enrollmentService.recomputeAllEnrollCount()
                : enrollmentService.recomputeEnrollCount(courseId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean grantEnroll(Long userId, Long courseId, String reason) {
        if (userMapper.selectById(userId) == null) throw new BusinessException("用户不存在");
        if (courseMapper.selectById(courseId) == null) throw new BusinessException("课程不存在");
        boolean granted = enrollmentService.grantEnroll(userId, courseId, "grant", null, reason);
        // 计数只由重算写：grant 只改关系行，报名数在这里补一次重算
        if (granted) enrollmentService.recomputeEnrollCount(courseId);
        return granted;
    }

    @Override
    public PageResult<CourseVO> courseList(Integer status, String keyword, Boolean deleted, long page, long size) {
        LambdaQueryWrapper<Course> wrapper = new LambdaQueryWrapper<>();
        if (status != null) wrapper.eq(Course::getStatus, status);
        // 管理端默认包含已软删（要能看到并恢复）；deleted=false 只看未删，true 只看已删
        if (deleted != null) wrapper.eq(Course::getDeleted, deleted ? 1 : 0);
        if (StrUtil.isNotBlank(keyword)) wrapper.like(Course::getCourseName, keyword);
        wrapper.orderByDesc(Course::getCreateTime);
        Page<Course> p = courseMapper.selectPage(new Page<>(page, size), wrapper);
        return new PageResult<>(p.getRecords().stream().map(CourseVO::of).toList(), p.getTotal());
    }

    @Override
    public PageResult<JobVO> jobList(Integer status, String keyword, Boolean deleted, long page, long size) {
        LambdaQueryWrapper<Job> wrapper = new LambdaQueryWrapper<>();
        if (status != null) wrapper.eq(Job::getStatus, status);
        if (deleted != null) wrapper.eq(Job::getDeleted, deleted ? 1 : 0);
        if (StrUtil.isNotBlank(keyword)) wrapper.like(Job::getJobName, keyword);
        wrapper.orderByDesc(Job::getCreateTime);
        Page<Job> p = jobMapper.selectPage(new Page<>(page, size), wrapper);
        List<JobVO> vos = p.getRecords().stream().map(JobVO::of).toList();
        fillRealApplyCount(vos);
        return new PageResult<>(vos, p.getTotal());
    }

    /**
     * 用 job_apply 的实时行数覆盖 job.apply_count。
     *
     * <p>后台列表原来直接读 job.apply_count，而种子数据里这个字段是写死的展示值
     * （14、23、31…），和真实投递记录对不上。管理端要的是「有多少人投过」，
     * 必须按 job_apply 现算；一次 group by 取整页，避免 N+1。
     */
    private void fillRealApplyCount(List<JobVO> vos) {
        if (vos.isEmpty()) return;
        List<Long> jobIds = vos.stream().map(JobVO::getId).toList();
        List<Map<String, Object>> rows = jobApplyMapper.selectMaps(new QueryWrapper<JobApply>()
                .select("job_id AS jobId", "COUNT(*) AS cnt")
                .in("job_id", jobIds)
                .groupBy("job_id"));
        Map<Long, Integer> counts = new HashMap<>();
        for (Map<String, Object> row : rows) {
            // Map 结果集的 key 是列标签，不做驼峰转换；两种写法都兜一下
            Object jobId = row.containsKey("jobId") ? row.get("jobId") : row.get("job_id");
            Object cnt = row.containsKey("cnt") ? row.get("cnt") : row.get("CNT");
            if (jobId instanceof Number && cnt instanceof Number) {
                counts.put(((Number) jobId).longValue(), ((Number) cnt).intValue());
            }
        }
        vos.forEach(v -> v.setApplyCount(counts.getOrDefault(v.getId(), 0)));
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 下架课程：理由 → 状态 → 申请流水 → 通知讲师 → 失效缓存。 */
    private void offlineCourseInternal(Course course, String reason) {
        String cleanReason = requireReason(reason, "下架必须填写理由");
        course.setStatus(2);
        courseMapper.updateById(course);
        saveOfflineApply(3, course.getId(), cleanReason);
        noticeService.send(course.getTeacherId(), "course_offline", "课程已被下架",
                "你的课程《" + course.getCourseName() + "》已被管理员下架。理由：" + cleanReason,
                "course", course.getId());
        listCache.invalidate("course");
    }

    /** 下架职位：理由 → 状态 → 申请流水 → 通知发布企业 → 失效缓存。 */
    private void offlineJobInternal(Job job, String reason) {
        String cleanReason = requireReason(reason, "下架必须填写理由");
        job.setStatus(2);
        jobMapper.updateById(job);
        saveOfflineApply(4, job.getId(), cleanReason);
        noticeService.send(job.getPublisherId(), "job_offline", "职位已被下架",
                "你发布的职位《" + job.getJobName() + "》已被管理员下架。理由：" + cleanReason,
                "job", job.getId());
        listCache.invalidate("job");
    }

    /**
     * 管理员直接下架也要留一条申请流水：`apply_type` 3=课程下架 / 4=职位下架，
     * `status=1`（已通过），`reason` 就是管理员填的理由，`auditor_id` 是执行人。
     */
    private void saveOfflineApply(int applyType, Long targetId, String reason) {
        Apply apply = new Apply();
        apply.setApplyType(applyType);
        apply.setTargetId(targetId);
        apply.setApplicantId(UserContext.getUserId());
        apply.setReason(reason);
        apply.setStatus(1);
        apply.setAuditorId(UserContext.getUserId());
        apply.setAuditTime(LocalDateTime.now());
        applyMapper.insert(apply);
    }

    private String requireReason(String reason, String emptyMessage) {
        if (StrUtil.isBlank(reason)) throw new BusinessException(emptyMessage);
        String clean = reason.trim();
        if (clean.length() > 500) throw new BusinessException("理由不能超过 500 字");
        return clean;
    }

    private String nvl(String s) {
        return StrUtil.isBlank(s) ? "未填写公司" : s;
    }
}
