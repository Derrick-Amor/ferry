package seb.interview.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import seb.common.BusinessException;
import seb.entity.AiInterview;
import seb.entity.Job;
import seb.interview.config.InterviewProperties;
import seb.mapper.AiInterviewMapper;
import seb.mapper.JobMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 面试三态的唯一写入口：0 待开始 / 1 进行中 / 2 已完成。
 *
 * <p>这条约束不是为了好看：状态散落三处各写一遍，必然出现「already 2 又被改回 1」
 * 和「分数写了状态没变」的半截记录。所以本类的所有写入都是 CAS
 * （{@code UPDATE ... WHERE status = 期望值}），返回影响行数表示是否抢到这次转移；
 * Controller 与编排层一律不碰 {@code AiInterview#setStatus}。
 *
 * <p>错误文案也是这里定的（PRD §5.10 要求逐字断言）：
 * 越权 403「无权访问该面试」，状态冲突 400「面试已结束，无法继续作答」。
 */
@Service
public class InterviewStateService {

    private static final Logger log = LoggerFactory.getLogger(InterviewStateService.class);

    /** 状态：待开始 */
    public static final int STATUS_PENDING = 0;
    /** 状态：进行中 */
    public static final int STATUS_ONGOING = 1;
    /** 状态：已完成 */
    public static final int STATUS_FINISHED = 2;

    private final AiInterviewMapper interviewMapper;
    private final JobMapper jobMapper;
    private final InterviewProperties props;

    public InterviewStateService(AiInterviewMapper interviewMapper,
                                 JobMapper jobMapper,
                                 InterviewProperties props) {
        this.interviewMapper = interviewMapper;
        this.jobMapper = jobMapper;
        this.props = props;
    }

    /**
     * 只有学员（role=0）可以使用模拟面试。
     *
     * @param role 当前用户角色
     */
    public void assertRole(Integer role) {
        if (role == null || role != 0) {
            throw new BusinessException(403, "仅学生可使用模拟面试");
        }
    }

    /**
     * 读取并校验归属。
     *
     * @param userId 当前用户
     * @param id     面试ID
     * @return 面试实体
     */
    public AiInterview loadOwned(Long userId, Long id) {
        AiInterview interview = id == null ? null : interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException("面试不存在");
        }
        if (!interview.getUserId().equals(userId)) {
            throw new BusinessException(403, "无权访问该面试");
        }
        return interview;
    }

    /**
     * 按 ID 读一次（不校验归属）。给「并发落库后回读报告」这类内部场景用，
     * 对外一律走 {@link #loadOwned(Long, Long)}。
     *
     * @param id 面试ID
     * @return 面试实体，不存在为 null
     */
    public AiInterview loadById(Long id) {
        return id == null ? null : interviewMapper.selectById(id);
    }

    /**
     * 创建会话：绑定在架岗位，状态置 0，简历可选。
     *
     * @param userId     用户ID
     * @param jobId      岗位ID
     * @param resumeText 简历原文，可为空
     * @return 新建的面试（含自增ID）
     */
    public AiInterview create(Long userId, Long jobId, String resumeText) {
        Job job = jobId == null ? null : jobMapper.selectById(jobId);
        if (job == null || !Integer.valueOf(1).equals(job.getStatus())) {
            throw new BusinessException("职位不存在或已下架");
        }
        String resume = resumeText == null ? null : resumeText.trim();
        if (resume != null && resume.isEmpty()) {
            resume = null;
        }
        if (resume != null && resume.length() > props.getMaxResumeChars()) {
            throw new BusinessException("简历文本超过 " + props.getMaxResumeChars() + " 字，请精简后再提交");
        }
        AiInterview interview = new AiInterview();
        interview.setUserId(userId);
        interview.setJobId(jobId);
        interview.setStatus(STATUS_PENDING);
        interview.setResumeText(resume);
        interviewMapper.insert(interview);
        log.info("[interview] 创建会话 id={} userId={} jobId={} hasResume={}",
                interview.getId(), userId, jobId, resume != null);
        return interview;
    }

    /**
     * 提交回答 / 出题前的前置校验：会话必须已经开始。
     *
     * @param interview 面试
     */
    public void requireStarted(AiInterview interview) {
        if (!Integer.valueOf(STATUS_ONGOING).equals(interview.getStatus())) {
            throw new BusinessException("还没有可回答的题目");
        }
    }

    /**
     * 已完成会话禁止任何写入。
     *
     * @param interview 面试
     */
    public void requireNotFinished(AiInterview interview) {
        if (Integer.valueOf(STATUS_FINISHED).equals(interview.getStatus())) {
            throw new BusinessException("面试已结束，无法继续作答");
        }
    }

    /**
     * 第一道题落库后 0→1。抢不到说明别人已经推进过，属于正常竞态，不抛异常。
     *
     * @param interviewId 面试ID
     */
    public void onFirstTurnSaved(Long interviewId) {
        int rows = interviewMapper.casStatus(interviewId, STATUS_PENDING, STATUS_ONGOING);
        if (rows == 0) {
            log.debug("[interview] 0->1 未抢到（已是进行中） id={}", interviewId);
        }
    }

    /**
     * 报告落库 + 1→2。写分数与写状态在同一条语句里，避免半截记录。
     *
     * @param interviewId 面试ID
     * @param reportJson  报告 JSON
     * @param score       总分，样本不足时为 null
     * @param tech        技术准确度，可 null
     * @param structure   表达结构，可 null
     * @param match       岗位匹配度，可 null
     * @return true 表示本次抢到并写成功
     */
    public boolean finish(Long interviewId, String reportJson, BigDecimal score,
                          BigDecimal tech, BigDecimal structure, BigDecimal match) {
        int rows = interviewMapper.markFinished(interviewId, reportJson, score, tech, structure, match,
                LocalDateTime.now());
        if (rows == 0) {
            log.info("[interview] 报告落库未抢到（已被并发请求完成） id={}", interviewId);
        }
        return rows > 0;
    }

    /**
     * 是否旧版记录：已完成但没有 v2 报告。它只有总分，无法补造三维分与轮次。
     *
     * @param interview 面试
     * @return true 表示 legacy
     */
    public boolean isLegacy(AiInterview interview) {
        return Integer.valueOf(STATUS_FINISHED).equals(interview.getStatus())
                && (interview.getReportJson() == null || interview.getReportJson().isBlank());
    }
}
