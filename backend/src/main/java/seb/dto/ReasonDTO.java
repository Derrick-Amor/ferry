package seb.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 带理由的管理动作（下架 / 删除，契约 N14~N17）。
 *
 * <p>「理由必填」不写成 {@code @NotBlank}：下架与删除的固定文案不同
 * （「下架必须填写理由」/「删除必须填写理由」），由 Service 按动作给，
 * 否则同一个 DTO 只能给一句模糊的「理由不能为空」。
 * 长度上限统一 500，超了由这里拦，文案含「理由」。
 */
@Data
public class ReasonDTO {

    @Size(max = 500, message = "理由不能超过 500 字")
    private String reason;
}
