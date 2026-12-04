package seb.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
}
