package seb.vo;

import lombok.Data;

import java.util.List;

/**
 * 订单详情：订单头 + 明细。
 *
 * <p>用户端与管理员端共用这一个视图——两边看到的字段应当一致，
 * 如果哪天管理员需要额外字段（比如下单 IP、渠道），再拆 AdminOrderDetailVO。
 */
@Data
public class OrderDetailVO {

    private OrderVO order;

    private List<OrderItemVO> items;
}
