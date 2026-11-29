package seb.common;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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

    private static ResponseEntity<Result<Void>> json(Result<Void> body) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e) {
        return json(Result.fail(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getAllErrors().stream()
                .findFirst()
                .map(ObjectError::getDefaultMessage)
                .orElse("参数错误");
        return json(Result.fail(ResultCode.BAD_REQUEST.getCode(), msg));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception e) {
        e.printStackTrace();
        return json(Result.fail(ResultCode.ERROR));
    }
}
