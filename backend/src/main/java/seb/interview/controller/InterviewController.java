package seb.interview.controller;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.common.Result;
import seb.interview.dto.InterviewAnswerDTO;
import seb.interview.dto.InterviewCreateDTO;
import seb.interview.dto.InterviewQuestionDTO;
import seb.interview.service.InterviewService;
import seb.interview.vo.InterviewAnswerVO;
import seb.interview.vo.InterviewCreateVO;
import seb.interview.vo.InterviewDetailVO;
import seb.interview.vo.InterviewListVO;
import seb.interview.vo.InterviewReportVO;

/**
 * 模拟面试接口（7 个 endpoint，其中 2 个 SSE）。
 *
 * <p><b>守卫顺序很重要。</b> 两个 SSE 方法的前置校验全部在
 * {@link InterviewService} 里、创建 {@code SseEmitter} 之前完成：
 * 抛出 {@code BusinessException} 时返回的是 JSON（{@code HTTP 200 + body.code}），
 * 前端 {@code fetch} 看到 content-type 不是 {@code event-stream} 就进错误分支。
 * 这也是为什么 Controller 里只做「设响应头 + 调用 Service」，不写任何 if。
 *
 * <p><b>鉴权：</b> 拦截器只保证「带了合法 Bearer」，角色校验（role=0）与归属校验
 * 都在 Service 里，避免 7 个方法各写一遍。
 *
 * <p><b>不 commit 敏感字段：</b> 面试中的响应体永不包含 rubric / verdicts / 分数，
 * 三个 VO 都是显式字段类而不是 Map，从结构上保证这一点（A6）。
 */
@RestController
@RequestMapping("/api/interview")
public class InterviewController {

    @Resource
    private InterviewService interviewService;

    /**
     * 创建会话。
     *
     * @param dto 岗位与简历
     * @return 会话摘要
     */
    @PostMapping
    public Result<InterviewCreateVO> create(@RequestBody(required = false) InterviewCreateDTO dto) {
        return Result.ok(interviewService.create(UserContext.getUserId(), dto));
    }

    /**
     * 会话详情 / 断线续答。
     *
     * @param id 面试ID
     * @return 详情
     */
    @GetMapping("/{id}")
    public Result<InterviewDetailVO> detail(@PathVariable Long id) {
        return Result.ok(interviewService.detail(UserContext.getUserId(), id));
    }

    /**
     * 出题 / 追问 / 换题（SSE）。
     *
     * @param id       面试ID
     * @param dto      出题参数，可省略（等价 auto）
     * @param response 用于关闭 Nginx 缓冲
     * @return SSE 发射器
     */
    @PostMapping(value = "/{id}/question",
            produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter question(@PathVariable Long id,
                               @RequestBody(required = false) InterviewQuestionDTO dto,
                               HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        try {
            return interviewService.streamQuestion(UserContext.getUserId(), id, dto);
        } catch (BusinessException e) {
            pinJsonBeforeRethrow(response);
            throw e;
        }
    }

    /**
     * 提交回答。
     *
     * @param id  面试ID
     * @param dto 轮次与回答
     * @return 下一步动作
     */
    @PostMapping("/{id}/answer")
    public Result<InterviewAnswerVO> answer(@PathVariable Long id,
                                            @RequestBody(required = false) InterviewAnswerDTO dto) {
        return Result.ok(interviewService.answer(UserContext.getUserId(), id, dto));
    }

    /**
     * 生成报告（SSE，幂等）。
     *
     * @param id       面试ID
     * @param force    true 表示跳过幂等回放，重新补评并生成（用于上次评估未完成的报告）
     * @param response 用于关闭 Nginx 缓冲
     * @return SSE 发射器
     */
    @PostMapping(value = "/{id}/report",
            produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter report(@PathVariable Long id,
                             @RequestParam(defaultValue = "false") boolean force,
                             HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        try {
            return interviewService.streamReport(UserContext.getUserId(), id, force);
        } catch (BusinessException e) {
            pinJsonBeforeRethrow(response);
            throw e;
        }
    }

    /**
     * 守卫失败时把响应类型钉成 JSON 再抛。
     *
     * <p>为什么需要这一手：这两个映射的 {@code produces} 含 {@code text/event-stream}，
     * 而客户端很可能带 {@code Accept: text/event-stream}。此时全局异常处理器要把
     * {@code Result} 写成 JSON，会因为「没有可接受的表示」直接变成 406、body 为空，
     * 前端只能显示兜底文案。Spring 在 {@code writeWithMessageConverters} 里有一条
     * {@code isContentTypePreset} 分支：响应头已有具体 Content-Type 时跳过协商直接用。
     * 预先设成 JSON，守卫失败的响应就稳定是 {@code 200 + application/json + body.code}。
     *
     * <p>成功路径不受影响：这里只在抛异常前设置，正常返回 {@code SseEmitter} 时
     * 响应类型仍由 Spring 的 event-stream 处理器决定。
     *
     * @param response 当前响应
     */
    private void pinJsonBeforeRethrow(HttpServletResponse response) {
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    }

    /**
     * 读取已完成的报告。
     *
     * @param id 面试ID
     * @return 新报告或旧记录
     */
    @GetMapping("/{id}/report")
    public Result<InterviewReportVO> getReport(@PathVariable Long id) {
        return Result.ok(interviewService.getReport(UserContext.getUserId(), id));
    }

    /**
     * 我的面试列表。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数，上限 50
     * @return 列表
     */
    @GetMapping("/my")
    public Result<InterviewListVO> my(@RequestParam(defaultValue = "1") Integer page,
                                      @RequestParam(defaultValue = "10") Integer size) {
        return Result.ok(interviewService.list(UserContext.getUserId(), page, size));
    }
}
