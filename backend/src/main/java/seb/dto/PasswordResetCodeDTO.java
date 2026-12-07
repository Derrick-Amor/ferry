package seb.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 申请重置密码的短信验证码。
 *
 * <p>只收手机号，不收新密码：验证码是「证明你是这个手机号的主人」，
 * 改密码是下一步的事。两步拆开的好处是发送接口可以被限频，
 * 而重置接口只在验证码正确时才落库。
 */
@Data
public class PasswordResetCodeDTO {

    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[0-9]{10}$", message = "手机号必须为11位数字")
    private String phone;
}
