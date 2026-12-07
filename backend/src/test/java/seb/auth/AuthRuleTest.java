package seb.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 路径 → 角色白名单（B4）。
 *
 * <p>这张表与前端 {@code router.meta.roles} 是同一份契约，两边错一处就会出现
 * 「菜单看不见但接口能调」。这里把容易写错的几组钉住：
 * {@code /api/job/my} 是企业、{@code /api/job/my/applications} 是学生；
 * {@code /api/course/applyList} 是讲师、{@code POST /api/course/{id}/review} 是学员+讲师。
 */
class AuthRuleTest {

    private static Set<Integer> roles(String method, String path) {
        return AuthRule.requiredRoles(path, method);
    }

    @Test
    @DisplayName("管理员路径只认 role=2")
    void adminPaths() {
        assertThat(roles("GET", "/api/admin/course/list")).containsExactly(2);
        assertThat(roles("POST", "/api/apply/audit")).containsExactly(2);
        assertThat(roles("GET", "/api/apply/pending")).containsExactly(2);
    }

    @Test
    @DisplayName("讲师入口：课程申请 / 上传 / 我发布的课程")
    void teacherPaths() {
        assertThat(roles("POST", "/api/course/applyList")).containsExactly(1);
        assertThat(roles("POST", "/api/course/offline")).containsExactly(1);
        assertThat(roles("POST", "/api/course/upload/cover")).containsExactly(1);
        assertThat(roles("GET", "/api/course/my-published")).containsExactly(1);
    }

    @Test
    @DisplayName("企业入口：职位发布 / 我的职位 / 候选人 / 企业资料")
    void enterprisePaths() {
        assertThat(roles("POST", "/api/job/applyList")).containsExactly(3);
        assertThat(roles("POST", "/api/job/offline")).containsExactly(3);
        assertThat(roles("GET", "/api/job/my")).containsExactly(3);
        assertThat(roles("GET", "/api/job/my/applicants/1")).containsExactly(3);
        assertThat(roles("PUT", "/api/job/my/applicants/1")).containsExactly(3);
        assertThat(roles("GET", "/api/enterprise/my")).containsExactly(3);
    }

    @Test
    @DisplayName("课程消费侧：学员与讲师都可购物车 / 订单 / 学习 / 评价 / 收藏")
    void learnerPaths() {
        assertThat(roles("POST", "/api/cart/add")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("POST", "/api/order/pay/1")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("GET", "/api/course/study/1")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("POST", "/api/course/progress/chapter")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("GET", "/api/course/mine")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("GET", "/api/course/my/collections")).containsExactlyInAnyOrder(0, 1);
        assertThat(roles("POST", "/api/course/2/review")).containsExactlyInAnyOrder(0, 1);
    }

    @Test
    @DisplayName("学员专属：职位投递 / 收藏 / 我的投递 / 简历")
    void studentOnlyPaths() {
        assertThat(roles("GET", "/api/job/my/applications")).containsExactly(0);
        assertThat(roles("GET", "/api/job/my/collections")).containsExactly(0);
        assertThat(roles("POST", "/api/job/apply/1")).containsExactly(0);
        // D2：简历只服务投递，讲师与企业都不该拿到读简历的接口
        assertThat(roles("GET", "/api/resume/list")).containsExactly(0);
        assertThat(roles("POST", "/api/resume/upload")).containsExactly(0);
        assertThat(roles("DELETE", "/api/resume/1")).containsExactly(0);
    }

    @Test
    @DisplayName("公开/通用接口不限角色（返回 null = 登录即可）")
    void unrestrictedPaths() {
        assertThat(roles("GET", "/api/course/list")).isNull();
        assertThat(roles("GET", "/api/course/2")).isNull();
        assertThat(roles("GET", "/api/job/2")).isNull();
        assertThat(roles("GET", "/api/notice/list")).isNull();
        assertThat(roles("GET", "/api/user/info")).isNull();
    }

    @Test
    @DisplayName("同前缀不同角色：/api/job/my 与 /api/job/my/applications 不能互相覆盖")
    void jobMyPrefixDoesNotLeak() {
        assertThat(roles("GET", "/api/job/my")).containsExactly(3);
        assertThat(roles("GET", "/api/job/my/applications")).containsExactly(0);
        assertThat(roles("GET", "/api/job/my/collections")).containsExactly(0);
    }
}
