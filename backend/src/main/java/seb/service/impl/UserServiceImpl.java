package seb.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import seb.auth.JwtUtil;
import seb.common.BusinessException;
import seb.dto.ForgotPasswordDTO;
import seb.dto.LoginDTO;
import seb.dto.RegisterDTO;
import seb.dto.ResetPasswordDTO;
import seb.dto.UpdateUserInfoDTO;
import seb.entity.User;
import seb.mapper.UserMapper;
import seb.service.EnterpriseService;
import seb.service.UserService;
import seb.service.VerificationCodeService;
import seb.vo.LoginVO;
import seb.vo.UserVO;

import jakarta.annotation.Resource;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@link UserService} 的实现。
 */
@Service
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements UserService {

    /** 头像目录，位于上传根目录之下，由 WebMvcConfig 的 /uploads/** 映射对外提供 */
    private static final String AVATAR_DIR = "uploads/avatar";

    /** 头像大小上限。前端会先压一道，这里是不信任前端的那一道 */
    private static final long AVATAR_MAX_BYTES = 2 * 1024 * 1024L;

    @Resource
    private JwtUtil jwtUtil;

    @Resource
    private VerificationCodeService verificationCodeService;

    @Resource
    private EnterpriseService enterpriseService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void register(RegisterDTO dto) {
        long count = this.count(new QueryWrapper<User>().eq("username", dto.getUsername()));
        if (count > 0) throw new BusinessException("用户名已存在");
        // 昵称是选填项，空串 / 空白串都要按「未填写」处理。
        // 只判 != null 的话，前端表单初值 nickname: '' 会被当成真实昵称参与查重，
        // 库里只要已存在空昵称用户，后续所有不填昵称的注册都会被误判为「昵称已被使用」；
        // 同时下面的用户名兜底分支也不会执行，昵称会被写成空串。
        String nickname = (dto.getNickname() == null || dto.getNickname().isBlank())
                ? null : dto.getNickname().trim();
        if (nickname != null
                && this.count(new QueryWrapper<User>().eq("nickname", nickname)) > 0) {
            throw new BusinessException("昵称已被使用");
        }
        if (dto.getEmail() != null
                && this.count(new QueryWrapper<User>().eq("email", dto.getEmail())) > 0) {
            throw new BusinessException("该邮箱已被注册");
        }
        // 身份：0 学生 / 1 讲师 / 3 企业。**2 管理员永远拒绝**（提权洞的入口）。
        // 这里不依赖 DTO 的 @Max：内部调用（脚本、批量导入）绕过校验时，脏值仍会落库。
        int role = dto.getRole() == null ? 0 : dto.getRole();
        if (role == 2) throw new BusinessException("角色不合法");
        if (role != 1 && role != 3) role = 0;
        // 同一手机号允许出现在不同身份下（TC_user_023 钉死的契约），因此这里按「手机号 + 角色」查重
        if (dto.getPhone() != null
                && this.count(new QueryWrapper<User>().eq("phone", dto.getPhone()).eq("role", role)) > 0) {
            throw new BusinessException("该手机号在此身份下已被使用");
        }
        User user = new User();
        user.setUsername(dto.getUsername());
        user.setPassword(BCrypt.hashpw(dto.getPassword(), BCrypt.gensalt()));
        user.setNickname(nickname != null ? nickname : dto.getUsername());
        user.setPhone(dto.getPhone());
        user.setEmail(dto.getEmail());
        user.setRole(role);
        user.setStatus(1);
        this.save(user);
        // 企业账号与档案同生共死：没有 enterprise 行的话，企业资料页直接「不存在」，
        // 后续职位发布也无处挂公司信息。名称取昵称，其次登录名。
        if (role == 3) {
            enterpriseService.createDefault(user.getId(),
                    nickname != null ? nickname : dto.getUsername());
        }
    }

    @Override
    public LoginVO login(LoginDTO dto) {
        User user = this.getOne(new QueryWrapper<User>().eq("username", dto.getUsername()));
        if (user == null || !BCrypt.checkpw(dto.getPassword(), user.getPassword())) {
            throw new BusinessException("用户名或密码错误");
        }
        if (user.getStatus() == 0) throw new BusinessException("账号已被禁用");
        user.setLastLoginTime(LocalDateTime.now());
        this.updateById(user);

        String token = jwtUtil.createToken(user.getId(), user.getRole());
        // 不能直接放 User 实体：会把 password 的 BCrypt 密文原样吐给前端
        return new LoginVO(token, UserVO.from(user));
    }

    @Override
    public UserVO getInfo(Long userId) {
        User user = this.getById(userId);
        if (user == null) throw new BusinessException("用户不存在");
        return UserVO.from(user);
    }

    @Override
    public void updateInfo(Long userId, UpdateUserInfoDTO dto) {
        User user = this.getById(userId);
        if (user == null) throw new BusinessException("用户不存在");

        // 用 UpdateWrapper 显式 set，而不是改完实体再 updateById：
        // MyBatis-Plus 的 updateById 默认忽略 null 字段，而「清空手机号/邮箱/头像」
        // 恰恰就是把列改成 null——走 updateById 会静默失效，接口返回成功但数据没变。
        LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<User>().eq(User::getId, userId);
        boolean changed = false;

        if (dto.getNickname() != null) {
            String nickname = dto.getNickname().trim();
            // 昵称在库里是 UNIQUE：空串只能存在一条，第二个空昵称用户会撞成 500。
            // 与其让数据库报错，不如在校验层说清楚。
            if (nickname.isEmpty()) throw new BusinessException("昵称不能为空");
            if (this.count(new QueryWrapper<User>().eq("nickname", nickname).ne("id", userId)) > 0) {
                throw new BusinessException("昵称已被使用");
            }
            update.set(User::getNickname, nickname);
            changed = true;
        }
        if (dto.getRealName() != null) {
            update.set(User::getRealName, dto.getRealName().trim());
            changed = true;
        }
        if (dto.getPhone() != null) {
            String phone = dto.getPhone().trim();
            // 与注册同口径：只要同角色下没人占用即可。用全局查重会让「另一身份占了这个号」
            // 的用户连自己的资料都保存不了（TC_user_023 允许跨身份同号）。
            if (!phone.isEmpty()
                    && this.count(new QueryWrapper<User>().eq("phone", phone)
                            .eq("role", user.getRole()).ne("id", userId)) > 0) {
                throw new BusinessException("该手机号在此身份下已被使用");
            }
            update.set(User::getPhone, phone.isEmpty() ? null : phone);
            changed = true;
        }
        if (dto.getEmail() != null) {
            String email = dto.getEmail().trim();
            if (!email.isEmpty()
                    && this.count(new QueryWrapper<User>().eq("email", email).ne("id", userId)) > 0) {
                throw new BusinessException("该邮箱已被使用");
            }
            update.set(User::getEmail, email.isEmpty() ? null : email);
            changed = true;
        }

        String replacedAvatar = null;
        if (dto.getAvatar() != null) {
            String avatar = dto.getAvatar().trim();
            if (!avatar.isEmpty() && !isSafeAvatar(avatar)) {
                throw new BusinessException("头像地址不合法");
            }
            replacedAvatar = user.getAvatar();
            update.set(User::getAvatar, avatar.isEmpty() ? null : avatar);
            changed = true;
        }
        if (!changed) return;

        this.update(update);
        // 恢复默认头像时把旧文件也清掉，别在上传目录里留下永远没人引用的图片
        if (dto.getAvatar() != null && dto.getAvatar().isBlank()) {
            deleteQuietly(replacedAvatar);
        }
    }

    @Override
    public String uploadAvatar(Long userId, MultipartFile file) {
        User user = this.getById(userId);
        if (user == null) throw new BusinessException("用户不存在");
        if (file == null || file.isEmpty()) throw new BusinessException("请选择要上传的图片");
        if (file.getSize() > AVATAR_MAX_BYTES) {
            throw new BusinessException("头像图片不能超过 2MB");
        }
        String ext = seb.common.ImageTypeSniffer.resolve(file);
        if (ext == null) {
            throw new BusinessException("头像仅支持 JPG、PNG、WebP、GIF 格式");
        }

        File dir = new File(AVATAR_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new BusinessException(500, "头像目录创建失败");
        }
        // 文件名由服务端生成：原文件名可能重复、可能带路径，也可能带脚本后缀
        String storedName = IdUtil.fastSimpleUUID() + ext;
        File dest = new File(dir, storedName);
        try {
            file.transferTo(dest.getAbsoluteFile());
        } catch (IOException e) {
            throw new BusinessException(500, "头像保存失败");
        }

        String url = "/" + AVATAR_DIR + "/" + storedName;
        String old = user.getAvatar();
        user.setAvatar(url);
        this.updateById(user);
        deleteQuietly(old);
        return url;
    }

    /**
     * 头像地址白名单：只接受本站上传目录与 http(s) 外链。
     *
     * <p>挡的是 {@code javascript:}、{@code data:text/html} 这类会在
     * {@code <img src>} 之外被当成可执行内容的协议。
     *
     * @param avatar 头像地址
     * @return true 表示可用
     */
    private boolean isSafeAvatar(String avatar) {
        if (avatar.startsWith("/uploads/") && !avatar.contains("..")) return true;
        return avatar.startsWith("https://") || avatar.startsWith("http://");
    }

    /**
     * 删除被替换掉的旧头像，失败不影响主流程。
     *
     * @param old 旧地址；不是本站上传目录时直接忽略
     */
    private void deleteQuietly(String old) {
        if (old == null || !old.startsWith("/" + AVATAR_DIR + "/") || old.contains("..")) return;
        try {
            File f = new File(old.substring(1));
            if (f.exists()) f.delete();
        } catch (Exception ignored) {
            // 旧文件删不掉最多留个孤儿文件，不该让「换头像」失败
        }
    }

    @Override
    public void resetPassword(Long userId, ResetPasswordDTO dto) {
        User user = this.getById(userId);
        if (user == null) throw new BusinessException("用户不存在");
        if (!BCrypt.checkpw(dto.getOldPassword(), user.getPassword())) {
            throw new BusinessException("原密码错误");
        }
        user.setPassword(BCrypt.hashpw(dto.getNewPassword(), BCrypt.gensalt()));
        this.updateById(user);
    }

    @Override
    public void forgotPassword(ForgotPasswordDTO dto) {
        // 手机号只在「同一身份」内唯一（TC_user_023），所以可能查到多条：
        // 不能用 getOne——命中两条会抛 TooManyResultsException 变成 500。
        List<User> users = this.list(new QueryWrapper<User>().eq("phone", dto.getPhone()));
        if (users.isEmpty()) throw new BusinessException("该手机号未注册");
        if (users.size() > 1) {
            throw new BusinessException("该手机号关联多个账号，请联系管理员重置密码");
        }
        User user = users.get(0);
        // 关键的一步：没有它，知道手机号就等于拥有该账号（S4 安全项 B1）
        verificationCodeService.verifyAndConsume(dto.getPhone(), dto.getCode());
        user.setPassword(BCrypt.hashpw(dto.getNewPassword(), BCrypt.gensalt()));
        this.updateById(user);
    }

    @Override
    public void sendPasswordResetCode(String phone) {
        // 不在这里校验「手机号是否已注册」：注册状态是账号信息，不该由这个公开接口透露。
        // 未注册的手机号也照常签发，只是永远用不上，攻击者拿不到任何有效信息。
        verificationCodeService.send(phone);
    }
}
