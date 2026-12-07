package seb.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import seb.common.BusinessException;
import seb.common.ResultCode;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import jakarta.annotation.Resource;


@Component
public class JwtInterceptor implements HandlerInterceptor {

    @Resource
    private JwtUtil jwtUtil;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 进门先清一次：preHandle 抛异常时 Spring 不会回调 afterCompletion
        // （HandlerExecutionChain.applyPreHandle 只在 preHandle 正常返回后才推进
        // interceptorIndex，抛异常时 triggerAfterCompletion 从 -1 起循环，一次都不执行），
        // 本方法又在校验前就 UserContext.set，残留值会跟着线程池线程活到下一个请求。
        // 公开接口（isPublic）不 set 也不 clear，正好是残留值的受害者，故在此兜底。
        UserContext.clear();

        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;

        String path = request.getRequestURI();
        if (isPublic(request, path)) {
            // 公开接口：若携带有效 token 也解析并写入上下文，
            // 便于课程详情等接口判断“是否已购买”等登录态信息，但不强制登录。
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                String token = auth.substring(7);
                if (jwtUtil.verify(token)) {
                    UserContext.set(jwtUtil.getUserId(token), jwtUtil.getRole(token));
                }
            }
            return true;
        }

        String auth = request.getHeader("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) {
            throw new BusinessException(ResultCode.UNAUTHORIZED.getCode(), "未登录");
        }
        String token = auth.substring(7);
        if (!jwtUtil.verify(token)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED.getCode(), "登录已过期");
        }

        Long userId = jwtUtil.getUserId(token);
        Integer role = jwtUtil.getRole(token);
        UserContext.set(userId, role);

        // B4：角色白名单统一由 AuthRule 判定（与前端 router.meta.roles 同一张表）。
        // 返 null = 登录即可；非 null 且不包含当前角色 → 403「无权限」。
        java.util.Set<Integer> allowed = AuthRule.requiredRoles(path, request.getMethod());
        if (allowed != null && !allowed.contains(role)) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "无权限");
        }
        return true;
    }
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }

    private boolean isPublic(HttpServletRequest request, String path) {
        if ("/api/user/register".equals(path) || "/api/user/login".equals(path)) return true;
        if ("/api/user/forgotPassword".equals(path)) return true;
        // 发验证码也必须是未登录可访问：忘记密码的人本来就登不进来
        if ("/api/user/passwordResetCode".equals(path)) return true;
        // 元数据清单（课程类型等）公开：发布页可能在登录态未知时就渲染下拉，
        // 且内容是公开的产品信息。不加进白名单的话，未登录用户拿到的是 401，
        // 前端只能退回本地常量兜底——等于这项接口白做。
        if (path.startsWith("/api/meta/")) return true;
        if ("GET".equalsIgnoreCase(request.getMethod())) {
            if ("/api/course/list".equals(path) || path.matches("/api/course/\\d+")) return true;
            // 评价列表是公开的（契约 N06）：详情页匿名进来也要能看到别人的评价，
            // 否则「暂无评分 / 一条评价都没有」对未登录用户永远是空的。
            if (path.matches("/api/course/\\d+/reviews")) return true;
            if ("/api/job/list".equals(path) || path.matches("/api/job/\\d+")) return true;
        }
        return false;
    }
}