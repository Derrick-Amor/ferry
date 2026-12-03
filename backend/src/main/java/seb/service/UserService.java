package seb.service;

import seb.dto.ForgotPasswordDTO;
import seb.dto.LoginDTO;
import seb.dto.RegisterDTO;
import seb.dto.ResetPasswordDTO;
import seb.dto.UpdateUserInfoDTO;
import seb.vo.LoginVO;
import seb.vo.UserVO;

import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 用户业务接口：注册、登录、资料与密码管理。
 *
 * <p>方法声明只包含业务能力。持久化 CRUD（getById / save / updateById 等）
 * 由实现类继承 MyBatis-Plus 的 ServiceImpl 获得，属于实现细节，不对外暴露。
 */
public interface UserService {

    /**
     * 注册新用户，密码以 BCrypt 加密后落库。
     *
     * @param dto 注册参数
     */
    void register(RegisterDTO dto);

    /**
     * 账号密码登录，成功后返回 token 与脱敏后的用户信息。
     *
     * @param dto 登录参数
     * @return 包含 {@code token} 与 {@code user} 两个键的 Map
     */
    LoginVO login(LoginDTO dto);

    /**
     * 查询指定用户的对外信息（不含密码）。
     *
     * @param userId 用户ID
     * @return 脱敏后的用户视图对象
     */
    UserVO getInfo(Long userId);

    /**
     * 更新当前用户的昵称、真实姓名、手机号、邮箱、头像。
     *
     * <p>手机号与邮箱都做了查重：前者是密码找回凭证，重复会让「忘记密码」无法定位账号；
     * 后者在注册时就是唯一的，编辑时不该破例。
     *
     * @param userId 用户ID
     * @param dto    待更新字段；为 null 的字段保持原值
     */
    void updateInfo(Long userId, UpdateUserInfoDTO dto);

    /**
     * 上传并替换头像。
     *
     * <p>只接受图片（jpg/png/webp/gif）且不超过 2MB。文件名由服务端生成，
     * 不用原文件名——原文件名既可能重复，也可能带路径。
     *
     * @param userId 用户ID
     * @param file   上传的图片
     * @return 可访问的头像地址（形如 {@code /uploads/avatar/xxx.png}）
     */
    String uploadAvatar(Long userId, MultipartFile file);

    /**
     * 校验原密码后修改密码。
     *
     * @param userId 用户ID
     * @param dto    原密码与新密码
     */
    void resetPassword(Long userId, ResetPasswordDTO dto);

    /**
     * 通过手机号重置密码（忘记密码场景）。
     *
     * @param dto 手机号与新密码
     */
    void forgotPassword(ForgotPasswordDTO dto);

    /**
     * 给已注册手机号签发重置验证码。
     *
     * @param phone 手机号
     */
    void sendPasswordResetCode(String phone);
}
