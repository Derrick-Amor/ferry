package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import seb.common.BusinessException;
import seb.dto.CartUpdateDTO;
import seb.entity.Cart;
import seb.entity.Course;
import seb.mapper.CartMapper;
import seb.mapper.CourseMapper;
import seb.service.CartService;
import seb.service.EnrollmentService;
import seb.vo.CartItemVO;

import jakarta.annotation.Resource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * {@link CartService} 的实现。
 */
@Service
public class CartServiceImpl extends ServiceImpl<CartMapper, Cart> implements CartService {

    @Resource private CourseMapper courseMapper;
    @Resource private EnrollmentService enrollmentService;

    @Override
    public List<CartItemVO> list(Long userId) {
        List<Cart> carts = this.list(new LambdaQueryWrapper<Cart>()
                .eq(Cart::getUserId, userId)
                .orderByDesc(Cart::getCreateTime));
        List<CartItemVO> result = new ArrayList<>();
        for (Cart c : carts) {
            Course course = courseMapper.selectById(c.getCourseId());
            CartItemVO vo = new CartItemVO();
            vo.setCartId(c.getId());
            vo.setCourseId(c.getCourseId());
            vo.setQuantity(c.getQuantity());
            vo.setChecked(c.getChecked());
            // 课程被删时保持 null，由 CartItemVO 上的 NON_NULL 负责「不输出这个键」，
            // 与原 HashMap 版本的行为一致
            if (course != null) {
                vo.setCourseName(course.getCourseName());
                vo.setPrice(course.getPrice());
                vo.setCoverImage(course.getCoverImage());
            }
            result.add(vo);
        }
        return result;
    }

    @Override
    public void add(Long userId, Long courseId) {
        Course course = courseMapper.selectById(courseId);
        // 软删课：status 仍是 1，只判 status 会把管理员已删除的课重新放进购物车
        if (course == null || course.getStatus() != 1
                || (course.getDeleted() != null && course.getDeleted() == 1)) {
            throw new BusinessException("课程不存在或已下架");
        }
        // 免费课不该进购物车：它没有价格，结算出来的就是 0 元垃圾订单，
        // pay() 还会给 enroll_count +1，与「首次学习 +1」重复计数；
        // B2 之后同一门免费课会在 user_course 上先写 source=order 再写 source=free，来源字段失真。
        // 放在「已购」之前判：免费课对已购者同样成立，但「无需购买」比「已购买」更根本。
        if (course.getIsFree() != null && course.getIsFree() == 1) {
            throw new BusinessException("免费课程无需购买，可直接开始学习");
        }
        // 讲师自己发布的课也不用买：学习权判定已经放行，购物车里再出现一次
        // 只会结算出一笔「自己给自己付钱」的订单。
        if (course.getTeacherId() != null && course.getTeacherId().equals(userId)) {
            throw new BusinessException("这是您发布的课程，可直接开始学习");
        }
        // 已购的课不能再进购物车。库和唯一键都拦不住这一步：
        // uk_cart_user_course 只防「同一门课加两次」，不防「买过之后再拿来加」；
        // 不拦的话用户能把已购课程重新下单，等于重复付费（S-5）。
        if (enrollmentService.isEnrolled(userId, courseId)) {
            throw new BusinessException("您已购买该课程，可直接开始学习");
        }
        Cart exist = this.getOne(new LambdaQueryWrapper<Cart>()
                .eq(Cart::getUserId, userId)
                .eq(Cart::getCourseId, courseId));
        if (exist != null) {
            // 课程是「一次购买、永久使用」：重复加购只保证在购物车里，不累加数量。
            // 之前 quantity+1 会让结算金额翻倍，且没有任何业务含义。
            exist.setQuantity(1);
            exist.setChecked(1);
            this.updateById(exist);
        } else {
            Cart cart = new Cart();
            cart.setUserId(userId);
            cart.setCourseId(courseId);
            cart.setQuantity(1);
            cart.setChecked(1);
            this.save(cart);
        }
    }

    @Override
    public void update(Long userId, Long id, CartUpdateDTO dto) {
        Cart cart = this.getById(id);
        if (cart == null || !cart.getUserId().equals(userId)) throw new BusinessException("购物车项不存在");
        // 课程不存在「买几份」，quantity 恒为 1；忽略前端传来的数量，避免老客户端把总价改错
        cart.setQuantity(1);
        if (dto.getChecked() != null) cart.setChecked(dto.getChecked());
        this.updateById(cart);
    }

    @Override
    public void delete(Long userId, Long id) {
        Cart cart = this.getById(id);
        if (cart == null || !cart.getUserId().equals(userId)) throw new BusinessException("购物车项不存在");
        this.removeById(id);
    }
}
