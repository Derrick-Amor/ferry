package seb.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 购物车条目视图。
 *
 * <p>{@code @JsonInclude(NON_NULL)} 不是随手加的：原来这个接口用 HashMap 拼装，
 * 课程被删掉时<b>根本不放</b> courseName/price/coverImage 这三个键，而不是放 null。
 * VO 默认会给 null 字段也输出，键就从「没有」变成「有且为 null」——对前端来说
 * 是两种不同的判断（`'courseName' in item` vs `item.courseName === null`）。
 * 保持 NON_NULL 才是真的行为不变。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CartItemVO {

    private Long cartId;

    private Long courseId;

    private Integer quantity;

    private Integer checked;

    private String courseName;

    private BigDecimal price;

    private String coverImage;
}
