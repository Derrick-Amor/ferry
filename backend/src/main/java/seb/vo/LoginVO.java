package seb.vo;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 登录结果：令牌 + 用户信息。
 *
 * <p>原来是个 HashMap，前端拿到的 `data.user.role` 全靠约定；写成 VO 之后
 * 至少键名是编译期可见的。注意 user 是 {@link UserVO} 而不是实体——
 * 实体里有 password 的 BCrypt 密文。
 */
@Data
@AllArgsConstructor
public class LoginVO {

    private String token;

    private UserVO user;
}
