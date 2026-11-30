package seb.interview.service;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import seb.interview.dto.InterviewAnswerDTO;
import seb.interview.dto.InterviewCreateDTO;
import seb.interview.dto.InterviewQuestionDTO;
import seb.interview.vo.InterviewAnswerVO;
import seb.interview.vo.InterviewCreateVO;
import seb.interview.vo.InterviewDetailVO;
import seb.interview.vo.InterviewListVO;
import seb.interview.vo.InterviewReportVO;

/**
 * 模拟面试的业务接口（7 个方法，对应 7 个 endpoint）。
 *
 * <p>两个 SSE 方法在<b>创建 emitter 之前</b>完成全部前置校验：
 * 校验失败抛 {@code BusinessException}，由全局异常处理器返回 JSON，
 * 前端 {@code fetch} 因 content-type 不是 {@code event-stream} 而进入错误分支——
 * 这正是「守卫前置」这个设计的验收方式（PRD §5.5）。
 */
public interface InterviewService {

    /**
     * 创建会话。
     *
     * @param userId 学员ID
     * @param dto    岗位与简历
     * @return 会话摘要
     */
    InterviewCreateVO create(Long userId, InterviewCreateDTO dto);

    /**
     * 会话详情 / 断线续答。
     *
     * @param userId 学员ID
     * @param id     面试ID
     * @return 详情（不含分数与 rubric）
     */
    InterviewDetailVO detail(Long userId, Long id);

    /**
     * 出题 / 追问 / 换题（SSE）。
     *
     * @param userId 学员ID
     * @param id     面试ID
     * @param dto    出题参数，可为 null（等价于 auto）
     * @return SSE 发射器
     */
    SseEmitter streamQuestion(Long userId, Long id, InterviewQuestionDTO dto);

    /**
     * 提交回答（同步完成单题评分）。
     *
     * @param userId 学员ID
     * @param id     面试ID
     * @param dto    轮次与回答
     * @return 下一步动作（不含分数）
     */
    InterviewAnswerVO answer(Long userId, Long id, InterviewAnswerDTO dto);

    /**
     * 生成报告（SSE，幂等）。
     *
     * @param userId 学员ID
     * @param id     面试ID
     * @return SSE 发射器
     */
    SseEmitter streamReport(Long userId, Long id, boolean force);

    /**
     * 读取已完成的报告。
     *
     * @param userId 学员ID
     * @param id     面试ID
     * @return 新报告或旧记录
     */
    InterviewReportVO getReport(Long userId, Long id);

    /**
     * 我的面试列表。
     *
     * @param userId 学员ID
     * @param page   页码，从 1 开始
     * @param size   每页条数，上限 50
     * @return 列表
     */
    InterviewListVO list(Long userId, int page, int size);
}
