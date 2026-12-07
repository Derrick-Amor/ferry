package seb.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import seb.auth.UserContext;

import java.sql.SQLException;
import java.util.Locale;

/**
 * 全局异常处理：业务错误一律 HTTP 200 + body.code（项目既有约定，196 条 pytest 与前端拦截器都只认 body.code）。
 *
 * <p>为什么用 {@code ResponseEntity} 而不是直接返回 {@code Result}：
 * SSE 端点（{@code /api/interview/{id}/question|report}）的客户端可能带
 * {@code Accept: text/event-stream}。若返回值交给 Spring 做内容协商，
 * 没有能把 {@code Result} 写成 event-stream 的转换器，最终会变成
 * HTTP 500 + 空 body（QA 缺陷 D5）。显式设置 {@code Content-Type: application/json}
 * 后，Spring 直接使用已确定的媒体类型，跳过协商，守卫失败也能带出 message。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 异常链深度上限：异常链理论上可能成环，加个硬上限免得死循环。 */
    private static final int MAX_CAUSE_DEPTH = 10;

    /** 认不出约束类型时的兜底文案（NOT NULL、字段超长等也会走这里）。 */
    private static final String GENERIC_CONSTRAINT_MESSAGE = "数据校验失败";

    private static ResponseEntity<Result<Void>> json(Result<Void> body) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e) {
        // 兜底清理登录态。拦截器 preHandle 抛异常时 Spring 不会回调 afterCompletion
        // （interceptorIndex 未推进，triggerAfterCompletion 从 -1 起循环），
        // 而 preHandle 已经先 set 过 UserContext，不在这里清就会残留到同线程的下一个请求，
        // 让匿名请求读到上一个用户的身份。JwtInterceptor 进门也清了一次，两处互为保险。
        try {
            return json(Result.fail(e.getCode(), e.getMessage()));
        } finally {
            UserContext.clear();
        }
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getAllErrors().stream()
                .findFirst()
                .map(ObjectError::getDefaultMessage)
                .orElse("参数错误");
        return json(Result.fail(ResultCode.BAD_REQUEST.getCode(), msg));
    }

    /**
     * 路径不存在。
     *
     * <p>不加这一条时，访问一个不存在的路径会落到 {@link #handleOther}，
     * 返回「500 系统异常」——把「你敲错地址了」说成「服务器炸了」，
     * 既误导调用方，也会污染错误告警。Spring 6.1 起由
     * {@code NoResourceFoundException} 表达这种情况。
     *
     * <p>这里刻意返回真正的 HTTP 404（而不是项目惯用的 200 + body.code）：
     * 路由层面的错误应该让网关、监控、浏览器都看得见，业务错误才用 200 + body.code。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNotFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(404, "接口不存在"));
    }

    /**
     * 缺少必填的查询参数。
     *
     * <p>和路径不存在同理：这是调用方的问题，不该变成 500。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(ResultCode.BAD_REQUEST.getCode(),
                        "缺少参数: " + e.getParameterName()));
    }

    /** 参数类型对不上（比如把 abc 传给 Long 型的 id）。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(ResultCode.BAD_REQUEST.getCode(),
                        "参数类型错误: " + e.getName()));
    }

    /** 方法不支持（比如对只读接口发 POST）。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(405, "请求方法不支持"));
    }

    /**
     * 上传文件超过 multipart 上限（application.properties 里是 10MB）。
     *
     * <p>不加这一条时会落到「系统异常」，用户看到的是「服务器炸了」，
     * 实际原因只是图片太大——这是最容易被当成 bug 报上来的一类错误。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleUploadTooLarge(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(ResultCode.BAD_REQUEST.getCode(), "上传文件过大，请压缩后重试"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception e) {
        // 未捕获异常必须带堆栈进日志：这是线上唯一能还原现场的东西。
        // 响应体仍只回通用文案（ResultCode.ERROR），不把堆栈或原始 message 泄露给前端。
        log.error("[global] 未捕获异常", e);
        // 同上：未捕获异常同样可能发生在 preHandle 之后或拦截器链中断时，
        // 统一在这里收尾，避免登录态跨请求串号。
        try {
            return json(Result.fail(ResultCode.ERROR));
        } finally {
            UserContext.clear();
        }
    }

    /**
     * 请求体读不出来。
     *
     * <p>最常见的原因不是「没传 body」，而是某个字段类型对不上——例如 DTO 里的
     * {@code Integer courseType} 收到 JSON 空串 {@code ""}，或 {@code Long id} 收到
     * {@code "abc"}。这类请求在进入 Controller 之前就被 Jackson 拒了，
     * 不加本方法时会落到 {@link #handleOther}，回「500 系统异常」——
     * 把「你传错了」说成「服务器炸了」，前端拿到 500 还会按系统故障重试。
     *
     * <p>异常 message 里带有出错字段的引用链（如
     * {@code through reference chain: seb.dto.CartDTO["productId"]}），
     * 这是定位问题的唯一线索，进日志；响应体只回通用文案，不回类名与字段名
     * （PRD A-X1-1 原本还要求文案里带字段名，已按「不泄露内部结构」降级）。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleBodyUnreadable(HttpMessageNotReadableException e) {
        log.warn("[global] 请求体无法解析: {}", e.getMessage());
        try {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    // 文案不含「体」字：PRD A-X1-1 的验收断言是「请求格式」，
                    // 而且「请求格式」比「请求体格式」覆盖面更大（查询参数、路径参数、
                    // multipart 边界错也都会落到这里）。同一句文案服务所有读不出来的请求。
                    .body(Result.fail(ResultCode.BAD_REQUEST.getCode(), "请求格式不正确，请检查提交内容"));
        } finally {
            // 与 handleBusiness 同理：异常可能发生在 preHandle 之后，收尾清登录态。
            UserContext.clear();
        }
    }

    /**
     * 数据库约束拒绝了这次写入。
     *
     * <p>触发源是 V1 里的 CHECK / UNIQUE / FOREIGN KEY。以 {@code course} 为例，
     * {@code chk_course_type CHECK (course_type in (1,2))} 会拒掉 {@code courseType=3}；
     * {@code job_apply} 的 {@code chk_job_apply_status} 只收 0~4。
     * 这些约束是**业务规则的最后一道闸**，触发说明调用方提交的数据不合法，
     * 属于 4xx 而不是 5xx——不拦就会落进 {@link #handleOther} 变成「系统异常」，
     * 掩盖真因、污染 5xx 告警，还让前端提示「稍后重试」而用户永远重试不成功。
     *
     * <p>文案按约束前缀分三类。前缀是迁移脚本里的命名约定
     * （{@code chk_} / {@code uk_} / {@code fk_}），比解析列名稳，也不依赖具体方言。
     *
     * <p>为什么要把异常链整段打进日志：约束名埋在 cause 里
     * （{@code UncategorizedSQLException → SQLException}），只打最外层那条 message
     * 往往只剩 "Error updating database."，定位不到具体是哪条约束拒绝的。
     * 日志是内部的，可以带 SQL 与表名；响应体不行，只回分类文案。
     *
     * <p><b>注意：只挂这一条 handler 拦不住 CHECK 违反。</b>
     * MySQL 8 的 CHECK 报 3819、NOT NULL 报 1048，两条都不在
     * {@code sql-error-codes.xml} 的 MySQL {@code dataIntegrityViolationCodes}
     * （630,839,840,893,1169,1215,1216,1217,1364,1451,1452,1557）里，
     * Spring 于是包成 {@link org.springframework.jdbc.UncategorizedSQLException}；
     * 只有唯一键 1062（→ DuplicateKeyException）和外键 1451/1452 才进
     * {@code DataIntegrityViolationException}。所以这里必须两条 handler 都挂，
     * 详见 {@link #handleUncategorizedSql}。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Result<Void>> handleDataIntegrity(DataIntegrityViolationException e) {
        return constraintRejected(e);
    }

    /**
     * 唯一键 / 外键以外的约束违反在 Spring 6 里会落到这个「无法归类」的包装类上。
     *
     * <p>实测（MySQL 8.0 + connector-j 8.3.0）：{@code courseType=3} 违反
     * {@code chk_course_type} 时抛的是 {@code UncategorizedSQLException}，
     * 不是 {@code DataIntegrityViolationException}。原因在
     * {@code spring-jdbc 的 sql-error-codes.xml}：MySQL 的
     * {@code dataIntegrityViolationCodes} 只列了
     * 630,839,840,893,1169,1215,1216,1217,1364,1451,1452,1557——
     * CHECK 的 3819 与 NOT NULL 的 1048 都不在内，于是被兜成「无法归类」。
     *
     * <p>所以「只加一条 {@code DataIntegrityViolationException} handler」
     * 在单测里可能全绿、线上却依旧是 500（我第一版就踩了这个坑，实测抓到）。
     *
     * <p>这个类同时承载真正的「SQL 写错了 / 表不存在」等故障，所以不能无条件当 4xx：
     * 只有坐实是约束违反才转 400，其余一律交回 {@link #handleOther}，
     * 保持 500 + 堆栈日志。判定见 {@link #isConstraintViolation}。
     */
    @ExceptionHandler(UncategorizedSQLException.class)
    public ResponseEntity<Result<Void>> handleUncategorizedSql(UncategorizedSQLException e) {
        if (!isConstraintViolation(e)) {
            // 不是约束问题（表不存在、权限不足、SQL 语法错……）：仍然按系统故障处理。
            return handleOther(e);
        }
        return constraintRejected(e);
    }

    /** 约束违反的统一出口：HTTP 400 + body.code 400 + 一条带完整异常链的 warn 日志。 */
    private static ResponseEntity<Result<Void>> constraintRejected(Exception e) {
        String detail = collectMessages(e);
        log.warn("[global] 数据约束拒绝写入: {}", detail, e);
        try {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Result.fail(ResultCode.BAD_REQUEST.getCode(), constraintMessage(detail)));
        } finally {
            UserContext.clear();
        }
    }

    /**
     * 判断异常链里是否有「完整性约束违反」。
     *
     * <p>两个信号，命中任一即算：
     * <ol>
     *   <li>SQLState 以 {@code 23} 开头——SQL 标准的 constraint violation 类别
     *       （23000 完整性约束、23502 NOT NULL、23505 唯一键……）。</li>
     *   <li>消息链里出现迁移脚本的约束名前缀 {@code chk_} / {@code uk_} / {@code fk_}。</li>
     * </ol>
     *
     * <p>第二个信号不是冗余，是必需的。实测 MySQL 8.0 + connector-j 8.3.0：
     * <pre>
     *   CHECK 违反  → SQLState=HY000, errorCode=3819, java.sql.SQLException
     *   NOT NULL 违反 → SQLState=23000, errorCode=1048
     *   唯一键违反   → SQLState=23000, errorCode=1062
     * </pre>
     * CHECK 这条 SQLState 是 {@code HY000}（"一般错误"），只按 SQLState 判会漏，
     * 漏掉就等于什么都没修——第一版只加了 {@code DataIntegrityViolationException}
     * 的 handler，线上仍是 500，就是这个原因。
     *
     * <p>反过来，表不存在（{@code 42S02}）、语法错（{@code 42000}）、连不上库
     * 这些都没有上述两个信号，一律交回 {@link #handleOther} 按 500 处理——
     * 把真的数据库故障说成「你填错了」同样是误导，而且会掩盖事故。
     */
    private static boolean isConstraintViolation(Throwable e) {
        if (hasIntegritySqlState(e)) return true;
        return mentionsConstraintPrefix(collectMessages(e));
    }

    /** 异常链里是否有 SQLState 前缀为 23 的 SQLException。 */
    private static boolean hasIntegritySqlState(Throwable e) {
        Throwable cur = e;
        for (int depth = 0; cur != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (cur instanceof SQLException sql
                    && sql.getSQLState() != null
                    && sql.getSQLState().startsWith("23")) {
                return true;
            }
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return false;
    }

    /**
     * 消息里是否提到迁移脚本定义的约束名。
     *
     * <p>{@code chk_} / {@code uk_} / {@code fk_} 是 V1 起的命名约定
     * （见 {@code db/migration/V1__ferry_schema.sql}）。新增约束必须沿用这个前缀，
     * 否则这里认不出来、只能退回 500——命名就是这里的契约。
     */
    private static boolean mentionsConstraintPrefix(String detail) {
        if (detail == null) return false;
        String lower = detail.toLowerCase(Locale.ROOT);
        return lower.contains("chk_") || lower.contains("uk_") || lower.contains("fk_");
    }

    /**
     * 把整条异常链的 message 拼成一个字符串。
     *
     * <p>约束名只出现在最内层的 {@code SQLException} 上（MySQL 的
     * "Check constraint 'chk_course_type' is violated."、"Duplicate entry ... for key
     * 'uk_user_username'"、"Cannot add or update a child row: ... CONSTRAINT `fk_cart_course`"），
     * 外层包装类只有 "Error updating database."，所以必须往 cause 里挖。
     */
    private static String collectMessages(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = e;
        for (int depth = 0; cur != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (cur.getMessage() != null && !cur.getMessage().isBlank()) {
                if (sb.length() > 0) sb.append(" | ");
                sb.append(cur.getMessage());
            }
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return sb.toString();
    }

    /**
     * 按约束名前缀把数据库拒绝翻译成用户能看懂、且不泄露表结构的文案。
     *
     * @param detail 整条异常链的 message（大小写不敏感匹配）
     * @return 给前端的文案；匹配不上时回 {@link #GENERIC_CONSTRAINT_MESSAGE}
     */
    private static String constraintMessage(String detail) {
        String lower = detail == null ? "" : detail.toLowerCase(Locale.ROOT);
        if (lower.contains("chk_")) return "数据不符合业务约束，请检查填写内容";
        if (lower.contains("uk_")) return "数据已存在，请勿重复提交";
        if (lower.contains("fk_")) return "关联数据不存在或已被删除";
        return GENERIC_CONSTRAINT_MESSAGE;
    }
}
