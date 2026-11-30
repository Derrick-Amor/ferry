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
import seb.vo.CartItemVO;

import jakarta.annotation.Resource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link CartService} 的实现。
 */
@Service
public class CartServiceImpl extends ServiceImpl<CartMapper, Cart> implements CartService {

    @Resource private CourseMapper courseMapper;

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
        if (course == null || course.getStatus() != 1) throw new BusinessException("课程不存在或已下架");
        Cart exist = this.getOne(new LambdaQueryWrapper<Cart>()
                .eq(Cart::getUserId, userId)
                .eq(Cart::getCourseId, courseId));
        if (exist != null) {
            exist.setQuantity(exist.getQuantity() + 1);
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
        if (dto.getQuantity() != null) cart.setQuantity(dto.getQuantity());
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
