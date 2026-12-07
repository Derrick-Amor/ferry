package seb.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RegisterDTO {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 20, message = "用户名长度需在3-20个字符之间")
    @Pattern(regexp = "^[a-zA-Z0-9_]+$", message = "用户名只能包含字母、数字和下划线")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 20, message = "密码长度需在6-20个字符之间")
    private String password;

    @Size(max = 20, message = "昵称不能超过20个字符")
    private String nickname;

    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[0-9]{10}$", message = "手机号必须为11位数字,以1开始,不得含有特殊字符")
    private String phone;

    @NotBlank(message = "邮箱不能为空")
    @Email(message = "邮箱格式不正确")
    private String email;

    /**
     * 注册身份：0 = 学生，1 = 讲师，3 = 企业。**2（管理员）永远不开放**。
     *
     * <p>B1 修过一次提权漏洞：改动前这里没有范围校验，而库里 {@code chk_user_role}
     * 允许 0/1/2，于是 {@code POST /api/user/register {"role":2}} 就能自助注册出管理员。
     * B4 把范围扩到 0/1/3 时**不能顺手放开成 {@code @Max(3)} 就完事**——
     * 服务层仍显式拒绝 2（{@code UserServiceImpl.register}）。
     *
     * <p>刻意不加 {@code @NotNull}：这一列以前允许不传（服务层按 0 处理）。
     */
    @Min(value = 0, message = "角色只能是 0(学生)、1(讲师) 或 3(企业)")
    @Max(value = 3, message = "角色只能是 0(学生)、1(讲师) 或 3(企业)")
    private Integer role;
}
