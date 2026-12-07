package seb.service;

import seb.entity.Course;

/**
 * 学习权（「已购」）的唯一判定入口。
 *
 * <p><b>为什么要单独抽一个服务</b>：改动前「已购」判断散在三处各写各的——
 * {@code CourseServiceImpl.canStudy/hasPurchased}、{@code CartServiceImpl.add}、
 * {@code OrderServiceImpl.create/pay}。结果是同一个事实在不同入口有不同口径：
 * 详情页说他已购买、购物车照样能加、订单照样能重复下。B2 把真相源从
 * 「已支付订单明细」切到 {@code user_course} 时，只要改这一个实现类就能全站生效；
 * 判定逻辑再留在三个 impl 里，那次切换必然漏掉其中一处。
 *
 * <p><b>B1 口径</b>：存在 {@code orders.status = 1} 的订单，且该订单的
 * {@code order_item.course_id} 命中该课程。注意一个用户在库里可以有多张已支付订单，
 * 所以不能只看「最近一张订单」。
 *
 * <p><b>B2 口径</b>（届时只改方法体，签名与所有调用点不动）：
 * {@code user_course} 有行且 {@code deleted = 0}。
 *
 * <p><b>签名已按 V4 的 {@code user_course} 列定死</b>（{@code source} /
 * {@code order_id} / {@code grant_reason}），这样 B2 接线时不必再动接口形状。
 */
public interface EnrollmentService {

    /**
     * 是否拥有该课程的学习权。
     *
     * @param userId   用户ID；为 null 时返回 false（匿名/未登录视为未购买）
     * @param courseId 课程ID；为 null 时返回 false
     * @return 已购为 true
     */
    boolean isEnrolled(Long userId, Long courseId);

    /**
     * 能不能学 = 免费课 或 已购。
     *
     * <p>注意与 {@link #isEnrolled} 的区别：免费课返回 true 但 {@code isEnrolled} 是 false。
     * 前端「继续学习 / 立即购买」按钮用的是这个语义（课程列表与详情页都靠它），
     * 所以它必须是唯一实现——两处各判一次「isFree==1 || 已购」，早晚会有一处漏掉免费课。
     *
     * @param userId 用户ID；匿名时只有免费课能学
     * @param course 课程实体；为 null 时返回 false
     * @return 可学习为 true
     */
    boolean canStudy(Long userId, Course course);

    /**
     * 授予学习权（复活式，单语句原子 UPSERT）。
     *
     * <p>{@code source} 只允许 {@code order} / {@code free} / {@code grant}
     * （V4 的 {@code chk_user_course_source}）；{@code orderId} 与 {@code grantReason}
     * 按来源互斥——{@code order} 只填 {@code orderId}，{@code free} 两者都空，
     * {@code grant} 只填 {@code grantReason}。
     *
     * <p>三种前置状态的行为：无行 → INSERT；有行且 {@code deleted=1} → 翻回 0 并覆盖来源；
     * 有行且 {@code deleted=0} → 幂等无变更（**不覆盖来源**）。
     * 唯一键 {@code uk_user_course} 不含 deleted，所以「复活」只能是更新同一行，
     * 不能插新行。实现放在 {@code UserCourseMapper} 的一条 SQL 里，Service 不做「先查再插」。
     *
     * @param userId      用户ID
     * @param courseId    课程ID
     * @param source      授权来源：{@code order} / {@code free} / {@code grant}
     * @param orderId     关联订单ID；仅 {@code source=order} 时有值
     * @param grantReason 人工授予理由；仅 {@code source=grant} 时有值
     * @return {@code true} = 本次调用**让该用户获得了学习权**（新 INSERT，或把
     *         {@code deleted=1} 的行复活成 0）；{@code false} = 此前**已有有效学习权**
     *         （{@code deleted=0}），本次幂等无变更。
     *         「复活」与「新增」在用户视角是同一件事，二者都返回 true。
     */
    boolean grantEnroll(Long userId, Long courseId, String source, Long orderId, String grantReason);

    /**
     * 单课报名人数重算，返回修正后的值。
     *
     * <p>B1 阶段返回 0 + WARN：真相源还没建立（没有 {@code user_course}），
     * 此时「重算」只能是拿订单明细再数一遍，与现在的 {@code enrollCount} 同义却更慢。
     * B2 落地后改为按 {@code user_course} 计数。
     *
     * @param courseId 课程ID
     * @return B1 恒为 0
     */
    int recomputeEnrollCount(Long courseId);

    /**
     * 全库报名人数重算（A-S2-5），返回被修正的课程数。
     *
     * <p>B1 阶段返回 0 + WARN，理由同 {@link #recomputeEnrollCount}。
     *
     * @return B1 恒为 0
     */
    int recomputeAllEnrollCount();
}
