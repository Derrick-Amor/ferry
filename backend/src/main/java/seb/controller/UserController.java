package seb.controller;

import seb.auth.UserContext;
import seb.common.Result;

import seb.service.UserService;
import seb.vo.LoginVO;
import seb.vo.UserVO;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.annotation.Resource;
import seb.dto.*;

import java.util.Map;

@RestController
@RequestMapping("/api/user")
public class UserController {

    @Resource
    private UserService userService;

    @PostMapping("/register")
    public Result<Void> register(@Validated @RequestBody RegisterDTO dto) {
        userService.register(dto);
        return Result.ok();
    }

    @PostMapping("/login")
    public Result<LoginVO> login(@Validated @RequestBody LoginDTO dto) {
        return Result.ok(userService.login(dto));
    }

    @PostMapping("/resetPassword")
    public Result<Void> resetPassword(@Validated @RequestBody ResetPasswordDTO dto) {
        userService.resetPassword(UserContext.getUserId(), dto);
        return Result.ok();
    }

    @GetMapping("/info")
    public Result<UserVO> info() {
        return Result.ok(userService.getInfo(UserContext.getUserId()));
    }

    @PutMapping("/info")
    public Result<Void> updateInfo(@Validated @RequestBody UpdateUserInfoDTO dto) {
        userService.updateInfo(UserContext.getUserId(), dto);
        return Result.ok();
    }

    /**
     * 上传头像。
     *
     * <p>单独一个接口而不是塞进 {@code PUT /info}：JSON 与 multipart 不能混在同一个请求里，
     * 而且图片上传要比改昵称慢得多，拆开后前端可以先传图、拿到地址再回显，
     * 不必等整个表单一起提交。
     *
     * @param file 图片文件
     * @return 头像可访问地址
     */
    @PostMapping("/avatar")
    public Result<Map<String, String>> uploadAvatar(@RequestParam("file") MultipartFile file) {
        String url = userService.uploadAvatar(UserContext.getUserId(), file);
        return Result.ok(Map.of("url", url));
    }

    /**
     * 申请重置密码的短信验证码。
     *
     * <p>与 {@code /forgotPassword} 拆成两步：这一步只证明「手机号在手」，
     * 并且可以按手机号限频；真正改密码要带着验证码来。
     */
    @PostMapping("/passwordResetCode")
    public Result<Void> sendPasswordResetCode(@Validated @RequestBody PasswordResetCodeDTO dto) {
        userService.sendPasswordResetCode(dto.getPhone());
        return Result.ok();
    }

    @PostMapping("/forgotPassword")
    public Result<Void> forgotPassword(@Validated @RequestBody ForgotPasswordDTO dto) {
        userService.forgotPassword(dto);
        return Result.ok();
    }

    @PostMapping("/logout")
    public Result<Void> logout() {
        return Result.ok();
    }
}
