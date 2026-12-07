package seb.vo;

import lombok.Data;
import seb.entity.Orders;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单对外视图（管理端列表用）。
 *
 * <p>订单表往后长出来的东西大概率是内部的：支付渠道流水号、回调原文、
 * 风控标记。这些一旦跟着实体直出，就等于把内部实现对前端公开了。
 */
@Data
public class OrderVO {

    private Long id;

    private String orderNo;

    private Long userId;

    private BigDecimal totalAmount;

    /** 0.待支付 1.已支付 2.已取消 3.已退款 */
    private Integer status;

    private LocalDateTime payTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * 实体转视图。
     *
     * @param order 实体；为 null 时返回 null
     * @return 视图对象
     */
    public static OrderVO of(Orders order) {
        if (order == null) {
            return null;
        }
        OrderVO vo = new OrderVO();
        vo.setId(order.getId());
        vo.setOrderNo(order.getOrderNo());
        vo.setUserId(order.getUserId());
        vo.setTotalAmount(order.getTotalAmount());
        vo.setStatus(order.getStatus());
        vo.setPayTime(order.getPayTime());
        vo.setCreateTime(order.getCreateTime());
        vo.setUpdateTime(order.getUpdateTime());
        return vo;
    }
}
