package seb.vo;

import lombok.Data;
import seb.entity.OrderItem;

import java.math.BigDecimal;

/**
 * 订单明细视图。下单时把课程名与价格<b>快照</b>进 order_item，
 * 所以这里取的是快照值，不是当前课程表的值——这正是不该直接返回实体之外的另一个理由：
 * 视图的语义是「当时成交的样子」，跟课程后续调价无关。
 */
@Data
public class OrderItemVO {

    private Long id;

    private Long orderId;

    private Long courseId;

    private String courseName;

    private BigDecimal price;

    private Integer quantity;

    public static OrderItemVO of(OrderItem item) {
        if (item == null) {
            return null;
        }
        OrderItemVO vo = new OrderItemVO();
        vo.setId(item.getId());
        vo.setOrderId(item.getOrderId());
        vo.setCourseId(item.getCourseId());
        vo.setCourseName(item.getCourseName());
        vo.setPrice(item.getPrice());
        vo.setQuantity(item.getQuantity());
        return vo;
    }
}
