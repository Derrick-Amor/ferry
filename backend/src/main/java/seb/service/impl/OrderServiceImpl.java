package seb.service.impl;

import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.entity.Cart;
import seb.entity.Course;
import seb.entity.OrderItem;
import seb.entity.Orders;
import seb.mapper.CartMapper;
import seb.mapper.CourseMapper;
import seb.mapper.OrderItemMapper;
import seb.mapper.OrdersMapper;
import seb.service.EnrollmentService;
import seb.service.OrderService;
import seb.vo.OrderDetailVO;
import seb.vo.OrderItemVO;
import seb.vo.OrderVO;

import jakarta.annotation.Resource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link OrderService} 的实现。
 */
@Service
public class OrderServiceImpl extends ServiceImpl<OrdersMapper, Orders> implements OrderService {

    @Resource private OrderItemMapper orderItemMapper;
    @Resource private OrdersMapper ordersMapper;
    @Resource private CartMapper cartMapper;
    @Resource private CourseMapper courseMapper;
    @Resource private EnrollmentService enrollmentService;

    /**
     * 购物车下单：写 orders -> 循环写 order_item -> 删除 cart，三步必须同生共死。
     * 缺事务时若 order_item 插入失败，会残留一条没有明细的空订单，且购物车项已被清空。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long create(Long userId, List<Long> cartIds) {
        if (cartIds == null || cartIds.isEmpty()) throw new BusinessException("请选择要结算的课程");
        List<Cart> carts = cartMapper.selectByIds(cartIds);
        if (carts == null || carts.isEmpty()) throw new BusinessException("购物车项不存在");
        // 数量对不上说明有购物车项在这两步之间被别人删了（或本来就不是这个用户的）。
        // 以前静默丢弃：用户勾了 3 门，结算出来只有 2 门，页面上没有任何提示——
        // 这是 QA 指出的洞。宁可让他刷新重试，也不能悄悄少下一门课。
        if (carts.size() != cartIds.size()) {
            throw new BusinessException("部分购物车项已被移除，请刷新后重试");
        }

        // 第 1 遍：校验 + 算总价，同时把课程实体存进 Map。
        // 第 2 遍写明细时直接复用，不再 selectById：一是省掉重复查询，
        // 二是避免两次读取之间课程被改价/下架造成的 TOCTOU（订单按 A 价算钱、
        // 明细按 B 价落库，两个数字对不上）。
        BigDecimal total = BigDecimal.ZERO;
        Map<Long, Course> courseById = new HashMap<>();
        for (Cart c : carts) {
            if (!c.getUserId().equals(userId)) throw new BusinessException("购物车项不属于当前用户");
            Course course = courseMapper.selectById(c.getCourseId());
            // 与列表口径一致：软删课 status 仍是 1，必须同时判 deleted，
            // 否则购物车里的旧条目可以把管理员已删除的课结算成订单
            if (course == null || course.getStatus() != 1
                    || (course.getDeleted() != null && course.getDeleted() == 1)) {
                throw new BusinessException("课程已下架");
            }
            // 免费课不能下单：购物车那一层已经拦了，但 cartIds 是可以绕过购物车逻辑
            // 直接构造的（旧购物车遗留项、并发下加购后立刻被别的入口改价），
            // 所以下单这一层必须自己再判一次。
            if (course.getIsFree() != null && course.getIsFree() == 1) {
                throw new BusinessException("免费课程无需下单，可直接开始学习");
            }
            // 讲师自己发布的课：canStudy 已放行，这里必须拦住绕过购物车的下单，
            // 否则会生成一笔自己买自己课程的订单，还会给报名数虚增 1。
            if (course.getTeacherId() != null && course.getTeacherId().equals(userId)) {
                throw new BusinessException("这是您发布的课程，无需购买");
            }
            // 逐项判已购：购物车可能是很久以前加的，期间用户可能在别处买过同一门课。
            // 抛 BusinessException 会被本方法的 @Transactional(rollbackFor) 回滚整单，
            // 不会留下「一半课程已下单」的半成品订单。
            if (enrollmentService.isEnrolled(userId, c.getCourseId())) {
                throw new BusinessException("您已购买该课程，无需重复下单");
            }
            courseById.put(course.getId(), course);
            total = total.add(course.getPrice().multiply(BigDecimal.valueOf(c.getQuantity())));
        }

        Orders order = new Orders();
        order.setOrderNo("ORD" + System.currentTimeMillis() + RandomUtil.randomNumbers(6));
        order.setUserId(userId);
        order.setTotalAmount(total);
        order.setStatus(0);
        this.save(order);

        for (Cart c : carts) {
            Course course = courseById.get(c.getCourseId());
            OrderItem item = new OrderItem();
            item.setOrderId(order.getId());
            item.setCourseId(course.getId());
            item.setCourseName(course.getCourseName());
            item.setPrice(course.getPrice());
            item.setQuantity(c.getQuantity());
            orderItemMapper.insert(item);
        }
        cartMapper.deleteByIds(cartIds);
        return order.getId();
    }

    @Override
    public PageResult<OrderVO> list(Long userId, Integer status, long page, long size) {
        LambdaQueryWrapper<Orders> wrapper = new LambdaQueryWrapper<Orders>()
                .eq(Orders::getUserId, userId)
                .orderByDesc(Orders::getCreateTime);
        if (status != null) wrapper.eq(Orders::getStatus, status);
        Page<Orders> p = this.page(new Page<>(page, size), wrapper);
        return new PageResult<>(p.getRecords().stream().map(OrderVO::of).toList(), p.getTotal());
    }

    @Override
    public OrderDetailVO detail(Long userId, Long id) {
        Orders order = this.getById(id);
        if (order == null || !order.getUserId().equals(userId)) throw new BusinessException("订单不存在");
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, id));
        OrderDetailVO vo = new OrderDetailVO();
        vo.setOrder(OrderVO.of(order));
        vo.setItems(items.stream().map(OrderItemVO::of).toList());
        return vo;
    }

    /**
     * 支付：原子占位改状态 → 写学习权 → 重算报名人数。三步顺序不可换。
     *
     * <p>改动前是「读状态 → 判已购 → updateById」，三个问题：
     * <ol>
     *   <li><b>并发重复支付</b>：两个请求同时读到 {@code status=0}，都能往下走，
     *       {@code enroll_count} 被 +2、{@code user_course} 被重复 UPSERT。QA 实测复现过。</li>
     *   <li>判已购与写状态之间没有原子性，判定结果随时会过期。</li>
     *   <li>计数用 {@code +1}，与「退款 / 管理员授予 / 免费开通」这些非订单路径必然对不上。</li>
     * </ol>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void pay(Long userId, Long id) {
        Orders order = this.getById(id);
        if (order == null || !order.getUserId().equals(userId)) throw new BusinessException("订单不存在");

        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, id));

        // 免费课拦截必须在原子占位之前：放到后面就会先把订单改成已支付再报错，
        // 即使事务回滚，这个顺序读起来也是错的（且一旦有人把方法标成 REQUIRES_NEW 就真错了）。
        for (OrderItem item : items) {
            Course course = courseMapper.selectById(item.getCourseId());
            if (course != null && course.getIsFree() != null && course.getIsFree() == 1) {
                throw new BusinessException("免费课程无需支付");
            }
            // 软删课不能支付：create() 已拦，但订单可能是在删除前创建的，
            // 支付时再判一次，避免「管理员已移除的课仍能付款成功」
            if (course != null && course.getDeleted() != null && course.getDeleted() == 1) {
                throw new BusinessException("课程已下架，无法支付");
            }
        }

        // ① 原子占位：谁先把 status 从 0 改成 1，谁才继续往下走。
        //    这里必须是「带条件的 UPDATE + 判受影响行数」，不能先 select 再 updateByid——
        //    后者不带 WHERE status=0，两个并发请求会双双成功。
        int claimed = ordersMapper.update(null,
                new LambdaUpdateWrapper<Orders>()
                        .eq(Orders::getId, id)
                        .eq(Orders::getUserId, userId)
                        .eq(Orders::getStatus, 0)
                        .set(Orders::getStatus, 1)
                        .set(Orders::getPayTime, LocalDateTime.now()));
        if (claimed != 1) {
            // 0 行受影响 = 状态已不是待支付（被别人付了 / 已取消 / 不存在）
            throw new BusinessException("订单状态不允许支付");
        }

        // ② 写学习权：source=order，来源订单ID 便于对账。
        //    已存在且 deleted=0 的行不会被覆盖来源（见 EnrollmentService.grantEnroll），
        //    所以「先免费开通、后买课」的人，来源仍是 free，退款逻辑不会误判。
        for (OrderItem item : items) {
            enrollmentService.grantEnroll(userId, item.getCourseId(), "order", id, null);
        }

        // ③ 重算报名人数：数一遍 user_course 写下来，不再 +1。
        //    放在写学习权之后，否则重算时刚写的那行还没进表。
        for (OrderItem item : items) {
            enrollmentService.recomputeEnrollCount(item.getCourseId());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long userId, Long id) {
        Orders order = this.getById(id);
        if (order == null || !order.getUserId().equals(userId)) throw new BusinessException("订单不存在");
        // 与 pay() 同一套 CAS：两个请求并发时，谁先把 status 从 0 改走谁生效。
        // 改动前是「读 status → 判 0 → 整行 updateById 写 2」，在 pay 与 cancel 交错时会
        // 出现「pay 收了钱、cancel 又把整行写回 2」——账实不符，比计数翻倍严重。
        int claimed = ordersMapper.update(null,
                new LambdaUpdateWrapper<Orders>()
                        .eq(Orders::getId, id)
                        .eq(Orders::getUserId, userId)
                        .eq(Orders::getStatus, 0)
                        .set(Orders::getStatus, 2));
        if (claimed != 1) {
            throw new BusinessException("仅待支付订单可取消");
        }
    }
}
