package seb.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 全局异常映射（A-X2-1 / A-X2-2 的单测口径）。
 *
 * <p>唯一键冲突在 HTTP 层不可构造：正常业务路径都先查重，绕过 Service 直接造重复数据
 * 又会被参数校验拦住。PRD 因此把 A-X2-1 降级为「单测断言」——直接构造
 * {@link DuplicateKeyException} 调 handler，验证它被转成 HTTP 400 + body.code=400，
 * 而不是冒到兜底分支变成 500「系统异常」。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("唯一键冲突（uk_*）→ HTTP 400 + code 400，文案不泄露约束名")
    void duplicateKeyMapsTo400() {
        ResponseEntity<Result<Void>> resp = handler.handleDataIntegrity(
                new DuplicateKeyException(
                        "Duplicate entry '13800000001' for key 'uk_user_phone'"));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getCode()).isEqualTo(400);
        assertThat(resp.getBody().getMessage()).contains("数据已存在");
        // 约束名只进日志，不进响应体
        assertThat(resp.getBody().getMessage()).doesNotContain("uk_", "user_phone");
    }

    @Test
    @DisplayName("CHECK 违反（chk_*）→ HTTP 400 + 业务约束文案，不泄露约束名/表名")
    void checkViolationMapsTo400() {
        ResponseEntity<Result<Void>> resp = handler.handleUncategorizedSql(
                new org.springframework.jdbc.UncategorizedSQLException(
                        "update", "UPDATE cart SET checked = 5",
                        new java.sql.SQLException(
                                "Check constraint 'chk_cart_checked' is violated.",
                                "HY000", 3819)));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getCode()).isEqualTo(400);
        assertThat(resp.getBody().getMessage()).contains("业务约束");
        assertThat(resp.getBody().getMessage()).doesNotContain("chk_", "cart");
    }
}
