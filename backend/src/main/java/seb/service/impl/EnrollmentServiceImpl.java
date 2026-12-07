package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import seb.common.BusinessException;
import seb.entity.Course;
import seb.entity.UserCourse;
import seb.mapper.CourseMapper;
import seb.mapper.UserCourseMapper;
import seb.service.EnrollmentService;

import jakarta.annotation.Resource;

/**
 * {@link EnrollmentService} 的实现。
 *
 * <p><b>B2 起的真相源是 {@code user_course}，不再看订单。</b>
 * B1 阶段临时按「已支付订单明细」判定，是因为那时这张表还不存在（V4 才建）。
 * 两边必须同时切换：{@code pay()} 写 {@code user_course} 而 {@code isEnrolled}
 * 还查订单的话，重复购买拦截会在「已支付但未回填」的窗口里失效。
 *
 * <p>语义边界（别合并，架构文档 §10 同样表述）：
 * <ul>
 *   <li>{@link #isEnrolled} = {@code user_course} 有行且 {@code deleted=0}；
 *       用于「我的课程」、报名数重算、可观测性。</li>
 *   <li>{@link #canStudy} = 自己的课 || 免费课 || {@code isEnrolled}；
 *       用于按钮与「能不能进学习页」。免费课即使一行 {@code user_course} 都没有，
 *       也返回 true（首访即开通，写库在 {@code study()} 里做）；讲师自己发布的课
 *       不需要购买，也不写学习权行（他只是作者，不是报名学员）。</li>
 * </ul>
 */
@Service
public class EnrollmentServiceImpl implements EnrollmentService {

    /** 学习权来源：订单支付 / 免费课开通 / 管理员授予（对应 V4 的 chk_user_course_source） */
    private static final String SOURCE_ORDER = "order";
    private static final String SOURCE_FREE = "free";
    private static final String SOURCE_GRANT = "grant";

    @Resource private UserCourseMapper userCourseMapper;
    @Resource private CourseMapper courseMapper;

    @Override
    public boolean isEnrolled(Long userId, Long courseId) {
        // 匿名 / 缺参一律「未购买」：调用方（详情页、列表）不为登录态分叉
        if (userId == null || courseId == null) return false;
        Long count = userCourseMapper.selectCount(
                new LambdaQueryWrapper<UserCourse>()
                        .eq(UserCourse::getUserId, userId)
                        .eq(UserCourse::getCourseId, courseId)
                        // 软删的行不算：退课/退款后不能再凭这一行进学习页
                        .eq(UserCourse::getDeleted, 0));
        return count != null && count > 0;
    }

    /**
     * {@inheritDoc}
     *
     * <p>判定顺序：<b>自己的课 → 免费课 → 已购</b>。
     *
     * <p>讲师是自己发布课程的作者，学习自己的课不需要付费，也不需要一行
     * {@code user_course}——报名数是「有多少学员」，把作者算进去是脏数据。
     * 但别人发布的付费课仍走 {@code isEnrolled}，该买还是得买。
     */
    @Override
    public boolean canStudy(Long userId, Course course) {
        if (course == null) return false;
        if (userId != null && course.getTeacherId() != null && course.getTeacherId().equals(userId)) return true;
        if (course.getIsFree() != null && course.getIsFree() == 1) return true;
        return isEnrolled(userId, course.getId());
    }

    /**
     * {@inheritDoc}
     *
     * <p>交付给 {@code UserCourseMapper} 的一条原子 UPSERT，Service 不做「先查再插」。
     * 先查再插在「同用户同课两笔不同订单并发支付」时会双 INSERT 撞唯一键，
     * 导致整笔交易回滚（钱扣了、购买失败）。
     *
     * <p>附加字段按来源互斥在这里兜底清空（{@code order} 只留 orderId、
     * {@code grant} 只留 reason、{@code free} 两者都清），调用方传错也不会写脏值。
     */
    @Override
    public boolean grantEnroll(Long userId, Long courseId, String source, Long orderId, String grantReason) {
        if (userId == null || courseId == null) return false;
        if (!SOURCE_ORDER.equals(source) && !SOURCE_FREE.equals(source) && !SOURCE_GRANT.equals(source)) {
            throw new BusinessException("无效的学习权来源");
        }
        Long orderIdToWrite = SOURCE_ORDER.equals(source) ? orderId : null;
        String reasonToWrite = SOURCE_GRANT.equals(source) ? grantReason : null;
        // 已有有效学习权 = 无事发生（N21：granted=false，且不得改写 source/order_id）。
        // 为什么不能只看下面 UPSERT 的 affectedRows：MySQL 在 CLIENT_FOUND_ROWS 下
        // 对「命中但值没变」的行返回 1 而不是 0，重复 grant 会被误判成 true（真库实测）。
        // 这里只做一次读判定，真正的写入仍是单语句 UPSERT——并发首授不会双 INSERT，
        // 最坏情况是两个并发 grant 都返回 true，结果仍幂等。
        if (isEnrolled(userId, courseId)) {
            return false;
        }
        int affected = userCourseMapper.grantEnroll(
                userId, courseId, source, orderIdToWrite, reasonToWrite);
        // affectedRows: 1=新插入, 2=复活软删行（或字段被改写）；0 在真库下基本不出现
        return affected > 0;
    }

    /**
     * {@inheritDoc}
     *
     * <p>直接调 {@code CourseMapper} 的重算语句，返回值就是受影响行数。
     * 不在这里自己算，是因为重算口径（{@code LEFT JOIN} + {@code COALESCE}）必须只有一份实现，
     * 否则「没有人获得学习权的课程要落 0」这种细节迟早会有一处写漏。
     */
    @Override
    public int recomputeEnrollCount(Long courseId) {
        if (courseId == null) return 0;
        return courseMapper.recountEnrollCount(courseId);
    }

    /**
     * {@inheritDoc}
     *
     * <p>返回受影响行数（即被重算的课程数），供 {@code N20} 的 {@code {fixed:n}} 使用。
     */
    @Override
    public int recomputeAllEnrollCount() {
        return courseMapper.recountAllEnrollCount();
    }
}
