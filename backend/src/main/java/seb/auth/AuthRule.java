package seb.auth;

import java.util.List;
import java.util.Set;

/**
 * 路径 → 角色白名单（B4，架构 §10.2）。
 *
 * <p>与前端 {@code router.meta.roles} 是同一张表的两个写点：前端改一处、这里必须同步改，
 * 否则典型症状是「菜单看不见但接口能调」（或反过来）。
 *
 * <p>匹配规则：按声明顺序取第一条命中的规则，因此**具体路径必须排在宽前缀之前**
 * （例如 {@code /api/course/applyList} 要排在 {@code POST /api/course/} 之前）。
 * 没有任何规则命中 = 登录即可，不额外限角色。
 *
 * <p>为什么不用「前缀 → 角色」的 Map：本项目的路径里存在同前缀不同角色的情况
 * （{@code /api/job/my} 是企业、{@code /api/job/my/applications} 是学生），
 * 单一前缀映射一定误伤。
 */
public final class AuthRule {

    public static final int STUDENT = 0;
    public static final int TEACHER = 1;
    public static final int ADMIN = 2;
    public static final int ENTERPRISE = 3;

    /**
     * 一条规则。
     *
     * @param method 限定方法（null = 任意方法）
     * @param path   路径（exact=true 时全等，否则前缀）
     * @param exact  是否全等匹配
     * @param roles  允许的角色
     */
    private record Rule(String method, String path, boolean exact, Set<Integer> roles) {
        boolean hit(String m, String p) {
            if (method != null && !method.equalsIgnoreCase(m)) return false;
            return exact ? p.equals(path) : p.startsWith(path);
        }
    }

    private static final Set<Integer> ADMIN_ONLY = Set.of(ADMIN);
    private static final Set<Integer> TEACHER_ONLY = Set.of(TEACHER);
    private static final Set<Integer> ENTERPRISE_ONLY = Set.of(ENTERPRISE);
    private static final Set<Integer> STUDENT_ONLY = Set.of(STUDENT);
    /** 课程的消费侧（购买/学习/评价/收藏）：教师拥有完整学生能力（产品决定 2026-12-06） */
    private static final Set<Integer> LEARNER = Set.of(STUDENT, TEACHER);

    private static final List<Rule> RULES = List.of(
            // ---- 管理员（审核与后台） ----
            new Rule(null, "/api/admin/", false, ADMIN_ONLY),
            new Rule(null, "/api/apply/pending", true, ADMIN_ONLY),
            new Rule(null, "/api/apply/audit", true, ADMIN_ONLY),
            new Rule(null, "/api/apply/audited", true, ADMIN_ONLY),

            // ---- 讲师（只管课） ----
            new Rule(null, "/api/course/applyList", true, TEACHER_ONLY),
            new Rule(null, "/api/course/offline", true, TEACHER_ONLY),
            new Rule(null, "/api/course/my-published", true, TEACHER_ONLY),
            new Rule(null, "/api/course/upload/", false, TEACHER_ONLY),
            // 课程编辑 / 修改申请：只有讲师能进；具体归属由 Service 校验 teacher_id
            new Rule(null, "/api/course/edit/", false, TEACHER_ONLY),
            new Rule(null, "/api/course/update/", false, TEACHER_ONLY),

            // ---- 企业（只管岗） ----
            new Rule(null, "/api/job/applyList", true, ENTERPRISE_ONLY),
            new Rule(null, "/api/job/offline", true, ENTERPRISE_ONLY),
            new Rule(null, "/api/job/my", true, ENTERPRISE_ONLY),
            new Rule(null, "/api/job/my/applicants", false, ENTERPRISE_ONLY),
            new Rule(null, "/api/enterprise/", false, ENTERPRISE_ONLY),

            // ---- 学员 + 讲师：课程消费侧（购买、学习、评价、收藏）----
            new Rule(null, "/api/cart/", false, LEARNER),
            new Rule(null, "/api/order/", false, LEARNER),
            new Rule(null, "/api/course/study/", false, LEARNER),
            new Rule(null, "/api/course/progress", false, LEARNER),
            new Rule(null, "/api/course/chapter/", false, LEARNER),
            new Rule(null, "/api/course/mine", true, LEARNER),
            new Rule(null, "/api/course/my/collections", true, LEARNER),
            new Rule("POST", "/api/course/", false, LEARNER),

            // ---- 学员专属：职位投递、收藏、面试、简历 ----
            // 简历只服务投递（职位侧本身就是学员专属），讲师/企业没有读他人简历的场景；
            // PRD §6 权限矩阵写的是「仅学员」，D2 把接口层与前端路由一起收口。
            new Rule(null, "/api/resume/", false, STUDENT_ONLY),
            new Rule(null, "/api/job/apply/", false, STUDENT_ONLY),
            new Rule(null, "/api/job/collect/", false, STUDENT_ONLY),
            new Rule(null, "/api/job/my/applications", true, STUDENT_ONLY),
            new Rule(null, "/api/job/my/collections", true, STUDENT_ONLY)
    );

    private AuthRule() {
    }

    /**
     * 该请求允许的角色。
     *
     * @param path   请求路径（不含 query）
     * @param method HTTP 方法
     * @return 允许的角色集合；{@code null} 表示不额外限角色（登录即可）
     */
    public static Set<Integer> requiredRoles(String path, String method) {
        for (Rule r : RULES) {
            if (r.hit(method, path)) return r.roles();
        }
        return null;
    }
}
