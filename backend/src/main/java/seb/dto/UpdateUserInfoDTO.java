package seb.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 个人资料编辑请求。
 *
 * <p>只收「用户自己能改」的字段：昵称、真实姓名、手机号、邮箱、头像。
 * 角色、状态、用户名不在这里——那三项属于账号本身，改它们要走管理端。
 *
 * <p>字段为 null 表示「这次不改」：前端只提交改动过的项，没提交的保持原值。
 */
@Data
public class UpdateUserInfoDTO {

    @Size(max = 20, message = "昵称不能超过20个字符")
    private String nickname;

    @Size(max = 20, message = "真实姓名不能超过20个字符")
    private String realName;

    /**
     * 手机号。
     *
     * <p>它同时是「忘记密码」的找回凭证，格式必须与注册时一致；
     * 允许空串表示清空（清空后无法用短信找回密码，这是用户的取舍）。
     */
    @Pattern(regexp = "^$|^1[0-9]{10}$", message = "手机号必须为11位数字，以1开头")
    private String phone;

    @Email(message = "邮箱格式不正确")
    @Size(max = 100, message = "邮箱不能超过100个字符")
    private String email;

    /**
     * 头像地址。
     *
     * <p>正常路径是走 {@code POST /api/user/avatar} 上传后由服务端回填，
     * 这里保留是为了兼容老前端与「恢复默认头像」（传空串）。
     * 服务端会校验协议，不接受 {@code javascript:} 这类伪协议。
     */
    @Size(max = 255, message = "头像地址过长")
    private String avatar;
}
