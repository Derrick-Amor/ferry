package seb.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import seb.dto.RegisterDTO;
import seb.entity.User;
import seb.mapper.UserMapper;
import seb.common.BusinessException;
import seb.service.impl.UserServiceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 注册的身份收敛（提权漏洞的回归测试）。
 *
 * <p>改动前的真实漏洞：{@code POST /api/user/register {"role":2}} 就能注册出管理员，
 * 因为服务层直接把 DTO 里的 role 落库，而库里的 {@code chk_user_role} 恰好允许 0/1/2。
 * 这条测试要钉住的是<b>服务层的兜底</b>——即使 DTO 上的 {@code @Min/@Max} 被绕过
 * （内部调用、将来有人手写 JSON 反序列化、注解被误删），落库的 role 也只会是 0 或 1。
 *
 * <p>为什么同时测「合法值不被误伤」：把所有 role 一律写成 0 也能让「role=2 → 0」变绿，
 * 但那会把讲师注册悄悄降级成学生，是另一种事故。
 */
class UserServiceImplTest {

    private UserMapper userMapper;
    private EnterpriseService enterpriseService;
    private UserServiceImpl service;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        enterpriseService = mock(EnterpriseService.class);
        service = new UserServiceImpl();
        // ServiceImpl 的 baseMapper 是容器注入的，单测里没有容器，用反射塞进去
        ReflectionTestUtils.setField(service, "baseMapper", userMapper);
        ReflectionTestUtils.setField(service, "enterpriseService", enterpriseService);
        // 用户名/昵称/邮箱/手机号一律「不冲突」
        when(userMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(userMapper.insert(any(User.class))).thenReturn(1);
    }

    private static RegisterDTO dto(Integer role) {
        RegisterDTO dto = new RegisterDTO();
        dto.setUsername("tmp_reg_case");
        dto.setPassword("Abc#123456");
        dto.setPhone("13900009001");
        dto.setEmail("tmp_reg_case@example.com");
        dto.setRole(role);
        return dto;
    }

    /** 取出真正落库的那个 User，断言它的 role。 */
    private int persistedRole(Integer inputRole) {
        service.register(dto(inputRole));
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).insert(captor.capture());
        assertThat(captor.getValue().getRole())
                .as("落库的 role 必须非 null（chk_user_role 不接受 NULL）")
                .isNotNull();
        return captor.getValue().getRole();
    }

    @Test
    @DisplayName("role=2（管理员）-> 直接拒绝，不落库")
    void adminRoleIsRejected() {
        assertThatThrownBy(() -> service.register(dto(2)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("角色不合法");
        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    @DisplayName("role=3（企业）-> 原样保留，并同事务创建 enterprise 档案")
    void enterpriseRoleIsKeptAndProfileCreated() {
        assertThat(persistedRole(3)).isEqualTo(3);
        verify(enterpriseService).createDefault(any(), any());
    }

    @Test
    @DisplayName("role=1（讲师）-> 原样保留，不能把所有注册都降级成学生")
    void teacherRoleIsKept() {
        assertThat(persistedRole(1)).isEqualTo(1);
    }

    @Test
    @DisplayName("role=0（学生）-> 原样保留")
    void studentRoleIsKept() {
        assertThat(persistedRole(0)).isZero();
    }

    @Test
    @DisplayName("role 为 null（历史调用方不传）-> 按学生处理")
    void nullRoleDefaultsToStudent() {
        assertThat(persistedRole(null)).isZero();
    }
}
