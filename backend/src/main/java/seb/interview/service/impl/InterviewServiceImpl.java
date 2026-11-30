package seb.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.entity.AiInterview;
import seb.entity.AiInterviewTurn;
import seb.entity.Job;
import seb.interview.config.InterviewProperties;
import seb.interview.dto.InterviewAnswerDTO;
import seb.interview.dto.InterviewCreateDTO;
import seb.interview.dto.InterviewQuestionDTO;
import seb.interview.model.GradeResult;
import seb.interview.model.InterviewTopic;
import seb.interview.model.NextAction;
import seb.interview.model.QuestionContext;
import seb.interview.model.QuestionDraft;
import seb.interview.model.ReportDocument;
import seb.interview.service.InterviewGradingService;
import seb.interview.service.InterviewLockRegistry;
import seb.interview.service.InterviewModelGateway;
import seb.interview.service.InterviewPromptBuilder;
import seb.interview.service.InterviewQuestionGenerator;
import seb.interview.service.InterviewReportService;
import seb.interview.service.InterviewService;
import seb.interview.service.InterviewStateService;
import seb.interview.support.InterviewJson;
import seb.interview.support.SseWriter;
import seb.interview.vo.InterviewAnswerVO;
import seb.interview.vo.InterviewCreateVO;
import seb.interview.vo.InterviewDetailVO;
import seb.interview.vo.InterviewListVO;
import seb.interview.vo.InterviewReportVO;
import seb.mapper.AiInterviewMapper;
import seb.mapper.AiInterviewTurnMapper;
import seb.mapper.JobMapper;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模拟面试的编排层：加锁 → 守卫 → 调模型 → 落库 → 推流。
 *
 * <p><b>线程模型（这决定了两条 SSE 的形状）：</b>
 * <ul>
 *   <li>出题：模型调用与落库都在<b>请求线程</b>里完成，落库成功后才把 emitter 交出去，
 *       推流在 {@link #streamExecutor} 的线程里做。这样守卫报错还能返回 JSON，
 *       打字机也还是真的在打字（事件在 emitter 交出之后才发，不会被提前缓冲成一坨）。</li>
 *   <li>报告：守卫之后立刻把 emitter 交出去，补评与聚合全在 worker 线程里跑——
 *       因为补评可能 30s，{@code progress} 事件必须在这期间持续发出，
 *       同步做完再返回就等于「进度条要等结束才出现」。</li>
 * </ul>
 *
 * <p>出题锁在请求线程里 {@code tryLock}、也在请求线程里 {@code unlock}（落库完成即释放），
 * 所以推流阶段不持锁：用户关页面不会把锁留在那儿。
 *
 * <p><b>事务边界：</b>写回答与写评分是两条独立的原子语句，中间那次 6s 的模型调用
 * 绝不在事务里。MySQL 连接池只有 10 个，7 个人同时答题就会把池占满。
 */
@Service
public class InterviewServiceImpl implements InterviewService {

    private static final Logger log = LoggerFactory.getLogger(InterviewServiceImpl.class);

    /** SSE emitter 超时，与 AssistantController 一致 */
    private static final long SSE_TIMEOUT_MS = 180_000L;

    /** 反问轮模型失败时的固定兜底文案（PRD §7.4 末段） */
    private static final String ASK_BACK_FALLBACK = "这个问题在岗位描述里没有对应的信息，建议在面试中直接问招聘方。";

    /** 反问轮模型参数：温度 0.3 / 600 tokens */
    private static final double ASK_BACK_TEMPERATURE = 0.3d;
    private static final int ASK_BACK_MAX_TOKENS = 600;

    /** 列表分页默认与上限 */
    private static final int DEFAULT_SIZE = 10;
    private static final int MAX_SIZE = 50;

    /** 与 JacksonConfig / 报告口径一致的时间格式 */
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 推流线程数：一次推流只占用 0.5~2s，8 个够 8 个并发会话同时打字 */
    private static final int STREAM_THREADS = 8;

    private final InterviewStateService state;
    private final InterviewLockRegistry locks;
    private final InterviewQuestionGenerator generator;
    private final InterviewGradingService grading;
    private final InterviewReportService reports;
    private final InterviewPromptBuilder prompts;
    private final InterviewModelGateway gateway;
    private final AiInterviewMapper interviewMapper;
    private final AiInterviewTurnMapper turnMapper;
    private final JobMapper jobMapper;
    private final InterviewProperties props;
    private final InterviewJson json;

    private final ExecutorService streamExecutor;

    public InterviewServiceImpl(InterviewStateService state,
                                InterviewLockRegistry locks,
                                InterviewQuestionGenerator generator,
                                InterviewGradingService grading,
                                InterviewReportService reports,
                                InterviewPromptBuilder prompts,
                                InterviewModelGateway gateway,
                                AiInterviewMapper interviewMapper,
                                AiInterviewTurnMapper turnMapper,
                                JobMapper jobMapper,
                                InterviewProperties props,
                                InterviewJson json) {
        this.state = state;
        this.locks = locks;
        this.generator = generator;
        this.grading = grading;
        this.reports = reports;
        this.prompts = prompts;
        this.gateway = gateway;
        this.interviewMapper = interviewMapper;
        this.turnMapper = turnMapper;
        this.jobMapper = jobMapper;
        this.props = props;
        this.json = json;
        AtomicInteger seq = new AtomicInteger();
        this.streamExecutor = Executors.newFixedThreadPool(STREAM_THREADS, r -> {
            Thread t = new Thread(r, "interview-sse-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        streamExecutor.shutdownNow();
    }

    // ------------------------------------------------------------------
    // 1. 创建会话
    // ------------------------------------------------------------------

    @Override
    public InterviewCreateVO create(Long userId, InterviewCreateDTO dto) {
        state.assertRole(UserContext.getRole());
        if (dto == null) {
            throw new BusinessException("职位不存在或已下架");
        }
        AiInterview interview = state.create(userId, dto.getJobId(), dto.getResumeText());
        Job job = jobMapper.selectById(dto.getJobId());
        return InterviewCreateVO.builder()
                .interviewId(interview.getId())
                .status(interview.getStatus())
                .jobName(job == null ? null : job.getJobName())
                .companyName(job == null ? null : job.getCompanyName())
                .city(job == null ? null : job.getCity())
                .build();
    }

    // ------------------------------------------------------------------
    // 2. 详情 / 断线续答
    // ------------------------------------------------------------------

    @Override
    public InterviewDetailVO detail(Long userId, Long id) {
        state.assertRole(UserContext.getRole());
        AiInterview interview = state.loadOwned(userId, id);
        List<AiInterviewTurn> turns = turnMapper.selectByInterview(id);
        Job job = jobMapper.selectById(interview.getJobId());

        int turnCount = 0;
        int voidedCount = 0;
        AiInterviewTurn pending = null;
        List<InterviewDetailVO.TurnVO> turnVOs = new ArrayList<>(turns.size());
        for (AiInterviewTurn t : turns) {
            boolean voided = Integer.valueOf(1).equals(t.getVoided());
            boolean answered = t.getAnswer() != null && !t.getAnswer().isBlank();
            // A7：turns 只放「问过且答过」的轮次（含已作废的已答行，带 voided:true）；
            // 未答的走 pending，否则前端会把空卡片渲染出来，turns.length 也对不上已答数
            if (answered) {
                turnVOs.add(toTurnVO(t));
            }
            if (voided) {
                voidedCount++;
                continue;
            }
            if (answered) {
                turnCount++;
            } else if (pending == null || t.getSeq() > pending.getSeq()) {
                pending = t;
            }
        }

        String resume = interview.getResumeText();
        boolean reportReady = Integer.valueOf(InterviewStateService.STATUS_FINISHED)
                .equals(interview.getStatus())
                && interview.getReportJson() != null && !interview.getReportJson().isBlank();

        return InterviewDetailVO.builder()
                .id(interview.getId())
                .jobId(interview.getJobId())
                .jobName(job == null ? null : job.getJobName())
                .companyName(job == null ? null : job.getCompanyName())
                .status(interview.getStatus())
                .hasResume(resume != null && !resume.isBlank())
                .resumeChars(resume == null ? 0 : resume.length())
                .turnCount(turnCount)
                .pending(pending == null ? null : InterviewDetailVO.PendingVO.builder()
                        .seq(pending.getSeq())
                        .topic(pending.getTopic())
                        .topicLabel(InterviewTopic.labelOf(pending.getTopic()))
                        .question(pending.getQuestion())
                        .isFollowup(pending.getParentSeq() != null)
                        .build())
                .turns(turnVOs)
                .swapRemaining(Math.max(0, props.getMaxSwap() - voidedCount))
                .reportReady(reportReady)
                .legacy(state.isLegacy(interview))
                .build();
    }

    // ------------------------------------------------------------------
    // 3. 出题 / 追问 / 换题（SSE）
    // ------------------------------------------------------------------

    @Override
    public SseEmitter streamQuestion(Long userId, Long id, InterviewQuestionDTO dto) {
        state.assertRole(UserContext.getRole());
        AiInterview interview = state.loadOwned(userId, id);
        state.requireNotFinished(interview);

        InterviewQuestionDTO req = dto == null ? new InterviewQuestionDTO() : dto;
        if (req.swap()) {
            if (turnMapper.countVoided(id) >= props.getMaxSwap()) {
                throw new BusinessException("换题次数已用完");
            }
            AiInterviewTurn pending = turnMapper.selectPending(id);
            if (pending == null || req.getSeq() == null || !req.getSeq().equals(pending.getSeq())) {
                throw new BusinessException("该题已作答，请勿重复提交");
            }
        }

        // 锁带持有者标识：释放时要比对，避免 TTL 过期后误删别人的锁
        String lockToken = locks.tryLock(id);
        if (lockToken == null) {
            throw new BusinessException("有一道题尚未作答，请先回答");
        }
        PreparedQuestion prepared;
        try {
            prepared = prepareQuestion(interview, req);
        } finally {
            // 落库已完成（或已失败）：推流不需要锁，用户关页面也不会把锁留在库里
            locks.unlock(id, lockToken);
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        SseWriter writer = new SseWriter(emitter, props.getStreamChunkChars(), props.getStreamChunkIntervalMs());
        try {
            streamExecutor.execute(() -> pushQuestion(prepared, id, writer));
        } catch (RuntimeException e) {
            writer.complete();
            throw e;
        }
        return emitter;
    }

    /**
     * 出题的「准备阶段」：判定主题位 → 调模型 → 落库。必须在锁内完成。
     *
     * @param interview 面试
     * @param req       请求
     * @return 已落库的轮次与推流所需元信息
     */
    private PreparedQuestion prepareQuestion(AiInterview interview, InterviewQuestionDTO req) {
        Long id = interview.getId();
        long start = System.currentTimeMillis();
        AiInterviewTurn pending = turnMapper.selectPending(id);

        String swapTopic = null;
        if (req.swap()) {
            swapTopic = pending == null ? null : pending.getTopic();
            if (turnMapper.voidPending(id, req.getSeq()) == 0) {
                // 另一个标签页已经把这道题答了：作废失败，不做「换了题但旧题还在待答」的错状态
                throw new BusinessException("该题已作答，请勿重复提交");
            }
            pending = null;
        } else if (pending != null) {
            // resumed 的唯一触发点：锁空闲但库里还有未答轮次（多标签页 / 刷新竞态）
            log.info("[interview] 命中 resumed id={} seq={}", id, pending.getSeq());
            return new PreparedQuestion(pending, false, true, 0L, props.getChatModel(), null);
        }

        int nextSeq = turnMapper.selectNextSeq(id);
        if (nextSeq > props.getMaxTurns()) {
            throw new BusinessException("本场轮次已达上限，请生成报告");
        }

        List<AiInterviewTurn> turns = turnMapper.selectByInterview(id);
        List<AiInterviewTurn> answered = new ArrayList<>();
        Set<String> asked = new HashSet<>();
        for (AiInterviewTurn t : turns) {
            if (Integer.valueOf(1).equals(t.getVoided())) {
                continue;
            }
            asked.add(t.getTopic());
            if (t.getAnswer() != null && !t.getAnswer().isBlank()) {
                answered.add(t);
            }
        }
        AiInterviewTurn last = answered.isEmpty() ? null : answered.get(answered.size() - 1);

        boolean followup = false;
        String followupReason = null;
        Integer parentSeq = null;
        InterviewTopic topic = null;

        if (swapTopic != null) {
            topic = InterviewTopic.of(swapTopic);
            if (topic == null) {
                topic = InterviewTopic.TECH;
            }
        } else if (last != null && !InterviewTopic.ASK_BACK.getCode().equals(last.getTopic())) {
            int usedOfTopic = turnMapper.countFollowupOfTopic(id, last.getTopic());
            int usedTotal = turnMapper.countFollowup(id);
            GradeResult grade = last.getGradeJson() == null
                    ? null : json.parse(last.getGradeJson(), GradeResult.class);
            if (generator.decideFollowup(grade, last, usedOfTopic, usedTotal) == NextAction.FOLLOWUP) {
                topic = InterviewTopic.of(last.getTopic());
                followup = true;
                parentSeq = last.getSeq();
                int chars = last.getAnswerChars() == null ? 0 : last.getAnswerChars();
                followupReason = grade == null || chars < props.getMinAnswerChars() ? "too_short" : "all_miss";
            }
        }

        if (topic == null) {
            topic = InterviewTopic.nextUnasked(asked);
            if (topic == null) {
                throw new BusinessException("五个主题位已答完，请生成报告");
            }
        }

        Job job = jobMapper.selectById(interview.getJobId());
        String jd = job == null ? null : job.getDescription();
        boolean askBack = topic == InterviewTopic.ASK_BACK && !followup;

        QuestionDraft draft;
        if (askBack) {
            draft = generator.askBackDraft();
        } else {
            QuestionContext ctx = QuestionContext.builder()
                    .interviewId(id)
                    .jobName(job == null ? null : job.getJobName())
                    .jobCategory(job == null ? null : job.getJobCategory())
                    .city(job == null ? null : job.getCity())
                    .education(job == null ? null : job.getEducation())
                    .experience(job == null ? null : job.getExperience())
                    .jd(jd)
                    .resumeText(interview.getResumeText())
                    .answeredTurns(answered)
                    .seq(nextSeq)
                    .topic(topic)
                    .followup(followup)
                    .parentSeq(parentSeq)
                    .parentQuestion(followup && last != null ? last.getQuestion() : null)
                    .parentAnswer(followup && last != null ? last.getAnswer() : null)
                    .followupReason(followupReason)
                    .build();
            draft = generator.generate(ctx, followup
                    ? InterviewQuestionGenerator.Kind.FOLLOWUP : InterviewQuestionGenerator.Kind.MAIN);
        }

        AiInterviewTurn turn = new AiInterviewTurn();
        turn.setInterviewId(id);
        turn.setSeq(nextSeq);
        turn.setTopic(topic.getCode());
        turn.setParentSeq(followup ? parentSeq : null);
        turn.setQuestion(draft.getQuestion());
        turn.setRubric(askBack ? "[]" : json.write(draft.getPoints()));
        turn.setCounted(askBack ? 0 : 1);
        turn.setVoided(0);
        turn.setGradeStatus(0);
        turn.setAnswerChars(0);
        try {
            turnMapper.insert(turn);
        } catch (DuplicateKeyException e) {
            // (interview_id, seq) 唯一键是最后一道闸：并发下另一个请求已经插过同一位次
            AiInterviewTurn exist = turnMapper.selectPending(id);
            if (exist != null) {
                log.info("[interview] 唯一键冲突，改走 resumed id={} seq={}", id, exist.getSeq());
                return new PreparedQuestion(exist, false, true,
                        System.currentTimeMillis() - start, props.getChatModel(), null);
            }
            throw new BusinessException("有一道题尚未作答，请先回答");
        }
        state.onFirstTurnSaved(id);

        long elapsed = System.currentTimeMillis() - start;
        log.info("[interview] 出题落库 id={} seq={} topic={} kind={} fallback={} elapsed={}ms",
                id, nextSeq, topic.getCode(), followup ? "followup" : "main",
                draft.isFallbackUsed(), elapsed);
        return new PreparedQuestion(turn, draft.isFallbackUsed(), false, elapsed,
                askBack ? "-" : props.getChatModel(), followup ? followupReason : null);
    }

    /**
     * 推流：meta → delta* → done。meta 必须先于第一个 delta。
     *
     * @param prepared    已落库的轮次
     * @param interviewId 面试ID
     * @param writer      SSE 工具
     */
    private void pushQuestion(PreparedQuestion prepared, Long interviewId, SseWriter writer) {
        AiInterviewTurn turn = prepared.turn();
        List<AiInterviewTurn> all = turnMapper.selectByInterview(interviewId);
        int turnCount = 0;
        int voided = 0;
        for (AiInterviewTurn t : all) {
            if (Integer.valueOf(1).equals(t.getVoided())) {
                voided++;
            } else {
                turnCount++;
            }
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("seq", turn.getSeq());
        meta.put("topic", turn.getTopic());
        meta.put("topicLabel", InterviewTopic.labelOf(turn.getTopic()));
        meta.put("kind", turn.getParentSeq() == null ? "main" : "followup");
        meta.put("parentSeq", turn.getParentSeq());
        meta.put("followupReason", prepared.followupReason());
        meta.put("fallbackUsed", prepared.fallbackUsed());
        meta.put("resumed", prepared.resumed());
        meta.put("swapRemaining", Math.max(0, props.getMaxSwap() - voided));
        if (!writer.send("meta", meta)) {
            writer.complete();
            return;
        }

        if (!writer.typewrite(turn.getQuestion())) {
            writer.complete();
            return;
        }

        Map<String, Object> done = new LinkedHashMap<>();
        done.put("seq", turn.getSeq());
        done.put("saved", true);
        done.put("elapsedMs", prepared.elapsedMs());
        done.put("model", prepared.model());
        done.put("fallbackUsed", prepared.fallbackUsed());
        done.put("turnCount", turnCount);
        writer.send("done", done);
        writer.complete();
    }

    // ------------------------------------------------------------------
    // 4. 提交回答
    // ------------------------------------------------------------------

    @Override
    public InterviewAnswerVO answer(Long userId, Long id, InterviewAnswerDTO dto) {
        state.assertRole(UserContext.getRole());
        String raw = dto == null || dto.getAnswer() == null ? "" : dto.getAnswer();
        if (raw.isBlank()) {
            throw new BusinessException("回答内容为空");
        }
        if (raw.codePointCount(0, raw.length()) > props.getMaxAnswerChars()) {
            throw new BusinessException("回答超过 " + props.getMaxAnswerChars() + " 字，请精简后再提交");
        }

        AiInterview interview = state.loadOwned(userId, id);
        state.requireNotFinished(interview);
        List<AiInterviewTurn> turns = turnMapper.selectByInterview(id);
        if (turns.isEmpty()) {
            throw new BusinessException("还没有可回答的题目");
        }

        Integer seq = dto.getSeq();
        AiInterviewTurn turn = null;
        for (AiInterviewTurn t : turns) {
            if (t.getSeq() != null && t.getSeq().equals(seq)) {
                turn = t;
                break;
            }
        }
        if (turn == null) {
            throw new BusinessException("面试不存在");
        }
        if (turn.getAnswer() != null) {
            throw new BusinessException("该题已作答，请勿重复提交");
        }
        if (Integer.valueOf(1).equals(turn.getVoided())) {
            throw new BusinessException("该题已作答，请勿重复提交");
        }
        AiInterviewTurn pending = turnMapper.selectPending(id);
        if (pending == null || !pending.getSeq().equals(turn.getSeq())) {
            throw new BusinessException("有一道题尚未作答，请先回答");
        }

        int chars = raw.replaceAll("\\s+", "").length();
        int rows = turnMapper.markAnswered(turn.getId(), raw, chars);
        if (rows == 0) {
            // 并发重复提交：唯一被接受的那一次已经写进去了
            throw new BusinessException("该题已作答，请勿重复提交");
        }
        state.onFirstTurnSaved(id);
        turn.setAnswer(raw);
        turn.setAnswerChars(chars);

        Job job = jobMapper.selectById(interview.getJobId());
        String jd = job == null ? null : job.getDescription();
        boolean askBack = InterviewTopic.ASK_BACK.getCode().equals(turn.getTopic());

        String aiReply = null;
        GradeResult grade = null;
        if (askBack) {
            // 反问轮不评分：用 JD 生成一段回答，写进 ai_reply
            aiReply = askBackReply(turn.getQuestion(), jd, job);
            turnMapper.updateAiReply(turn.getId(), aiReply);
        } else {
            InterviewGradingService.GradeAttempt attempt =
                    grading.grade(turn, raw, jd, props.getGradeTimeoutMs());
            grade = attempt.result();
            if (attempt.failed()) {
                // 「延后」不是「判死」：写 grade_status=0，报告阶段再用 12s 预算补评一次。
                // 写 2 会让这题永久不进三维分，而报告守门又会因为 failed 太多拒绝出报告，形成死锁。
                turnMapper.updateGrade(turn.getId(), 0, null);
                log.warn("[interview] GRADE_DEFERRED seq={} reason={}",
                        turn.getSeq(), attempt.failureReason());
            } else {
                turnMapper.updateGrade(turn.getId(), 1, json.write(grade));
            }
        }

        NextAction action;
        String followupReason = null;
        if (askBack) {
            action = NextAction.FINISH;
        } else {
            int usedOfTopic = turnMapper.countFollowupOfTopic(id, turn.getTopic());
            int usedTotal = turnMapper.countFollowup(id);
            action = generator.decideFollowup(grade, turn, usedOfTopic, usedTotal);
            if (action == NextAction.FOLLOWUP) {
                followupReason = chars < props.getMinAnswerChars() ? "too_short" : "all_miss";
            } else if (action == NextAction.NEXT) {
                Set<String> asked = new HashSet<>();
                for (AiInterviewTurn t : turnMapper.selectByInterview(id)) {
                    if (!Integer.valueOf(1).equals(t.getVoided())) {
                        asked.add(t.getTopic());
                    }
                }
                if (InterviewTopic.nextUnasked(asked) == null) {
                    action = NextAction.FINISH;
                }
            }
        }

        log.info("[interview] 提交回答 id={} seq={} chars={} next={} askBack={}",
                id, turn.getSeq(), chars, action.getCode(), askBack);

        return InterviewAnswerVO.builder()
                .seq(turn.getSeq())
                .answerChars(chars)
                .nextAction(action.getCode())
                .followupReason(followupReason)
                .answeredTopics(answeredTopicCount(id))
                .totalTopics(InterviewTopic.values().length)
                .aiReply(aiReply)
                .build();
    }

    /**
     * 反问轮：依据 JD 回答学员的问题。失败时用固定兜底文案，流程不中断（R8）。
     *
     * @param question 学员的问题
     * @param jd       岗位描述
     * @param job      岗位（取公司名）
     * @return 回答文本，永不为空
     */
    private String askBackReply(String question, String jd, Job job) {
        String system = prompts.askBackSystem(job == null ? null : job.getCompanyName());
        String user = prompts.askBackUser(question, jd);
        String reply = gateway.callText(system, user, ASK_BACK_TEMPERATURE, ASK_BACK_MAX_TOKENS,
                props.getAskbackTimeoutMs());
        if (reply == null || reply.isBlank()) {
            log.warn("[interview] 反问回答降级为固定文案");
            return ASK_BACK_FALLBACK;
        }
        return reply.trim();
    }

    /**
     * 已作答的计分主题位数（不含 ask_back）。
     *
     * @param interviewId 面试ID
     * @return 0~4
     */
    private int answeredTopicCount(Long interviewId) {
        Set<String> topics = new HashSet<>();
        for (AiInterviewTurn t : turnMapper.selectAnsweredTurns(interviewId)) {
            if (!Integer.valueOf(1).equals(t.getCounted())) {
                continue;
            }
            if (InterviewTopic.ASK_BACK.getCode().equals(t.getTopic())) {
                continue;
            }
            topics.add(t.getTopic());
        }
        return topics.size();
    }

    // ------------------------------------------------------------------
    // 5. 生成报告（SSE）
    // ------------------------------------------------------------------

    @Override
    public SseEmitter streamReport(Long userId, Long id, boolean force) {
        state.assertRole(UserContext.getRole());
        AiInterview interview = state.loadOwned(userId, id);

        boolean hasCountedAnswered = false;
        for (AiInterviewTurn t : turnMapper.selectAnsweredTurns(id)) {
            if (Integer.valueOf(1).equals(t.getCounted())) {
                hasCountedAnswered = true;
                break;
            }
        }
        // 已完成（含 legacy）走幂等回放，不受「没有计分轮次」的限制：
        // 旧记录本来就没有轮次，但它的报告页必须能打开（R2）。
        boolean finished = Integer.valueOf(InterviewStateService.STATUS_FINISHED).equals(interview.getStatus());
        if (!finished
                && (Integer.valueOf(InterviewStateService.STATUS_PENDING).equals(interview.getStatus())
                || !hasCountedAnswered)) {
            throw new BusinessException("还没开始作答，无法生成报告");
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        SseWriter writer = new SseWriter(emitter, props.getStreamChunkChars(), props.getStreamChunkIntervalMs());
        try {
            streamExecutor.execute(() -> runReport(id, writer, force));
        } catch (RuntimeException e) {
            writer.complete();
            throw e;
        }
        return emitter;
    }

    /**
     * 报告 worker：缓存命中 → 直接回放；否则补评 → 聚合 → 落库 → 推 report + done。
     *
     * @param interviewId 面试ID
     * @param writer      SSE 工具
     * @param force       true 表示跳过幂等回放，强制重跑补评与聚合
     */
    private void runReport(Long interviewId, SseWriter writer, boolean force) {
        long start = System.currentTimeMillis();
        try {
            AiInterview interview = state.loadById(interviewId);
            if (interview == null) {
                writer.send("error", errorOf("BAD_STATE", "面试不存在", false, 0, 0));
                writer.complete();
                return;
            }
            Job job = jobMapper.selectById(interview.getJobId());

            // 幂等：已完成直接回放，不调模型、不改分（A14）。
            // force=true 时跳过回放——用于「上次有轮次评估失败，想重评一次」：
            // 下面的补评只挑 needsGrading 的轮次（grade_status 0 或 2），
            // 所以已经评好的轮次不会被重打，也不会改分。
            if (!force && Integer.valueOf(InterviewStateService.STATUS_FINISHED).equals(interview.getStatus())) {
                boolean legacy = state.isLegacy(interview);
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("total", 0);
                meta.put("cached", true);
                meta.put("incomplete", null);
                meta.put("legacy", legacy);
                meta.put("estimatedMs", 0);
                if (!writer.send("meta", meta)) {
                    writer.complete();
                    return;
                }
                Object report = legacy
                        ? reports.legacyOf(interview)
                        : reports.reportOf(interview).getReport();
                writer.send("report", report);
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("interviewId", interviewId);
                done.put("status", InterviewStateService.STATUS_FINISHED);
                done.put("cached", true);
                done.put("elapsedMs", System.currentTimeMillis() - start);
                writer.send("done", done);
                writer.complete();
                return;
            }

            List<AiInterviewTurn> turns = turnMapper.selectByInterview(interviewId);
            List<AiInterviewTurn> todo = new ArrayList<>();
            for (AiInterviewTurn t : turns) {
                if (grading.needsGrading(t)) {
                    todo.add(t);
                }
            }
            int total = todo.size();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("total", total);
            meta.put("cached", false);
            meta.put("incomplete", null);
            meta.put("legacy", false);
            meta.put("estimatedMs", total == 0 ? 800L : total * 3000L);
            if (!writer.send("meta", meta)) {
                writer.complete();
                return;
            }

            String jd = job == null ? null : job.getDescription();
            int doneCount = 0;
            for (AiInterviewTurn t : todo) {
                InterviewGradingService.GradeAttempt attempt =
                        grading.grade(t, t.getAnswer(), jd, props.getReportGradeTimeoutMs());
                if (attempt.failed()) {
                    turnMapper.updateGrade(t.getId(), 2, null);
                    log.warn("[interview] 补评失败 seq={} reason={}", t.getSeq(), attempt.failureReason());
                } else {
                    turnMapper.updateGrade(t.getId(), 1, json.write(attempt.result()));
                }
                doneCount++;
                Map<String, Object> progress = new LinkedHashMap<>();
                progress.put("done", doneCount);
                progress.put("total", total);
                progress.put("seq", t.getSeq());
                progress.put("topic", t.getTopic());
                progress.put("topicLabel", InterviewTopic.labelOf(t.getTopic()));
                progress.put("phase", "grading");
                if (!writer.send("progress", progress)) {
                    writer.complete();
                    return;
                }
            }

            List<AiInterviewTurn> fresh = turnMapper.selectByInterview(interviewId);
            int countedAnswered = 0;
            int countedFailed = 0;
            for (AiInterviewTurn t : fresh) {
                if (!Integer.valueOf(1).equals(t.getCounted()) || t.getAnswer() == null
                        || t.getAnswer().isBlank()) {
                    continue;
                }
                countedAnswered++;
                if (Integer.valueOf(2).equals(t.getGradeStatus())) {
                    countedFailed++;
                }
            }
            // 模型抖动不该让学员白答一场：即使补评后仍有失败轮次，也照常生成报告。
            // 失败轮次 grade_status=2、不计入三维分、卡片标注「本题评估未完成」，
            // 报告用 incomplete="grade_incomplete" 如实说明分数只基于已评题目。
            // 旧实现在此按 failed*3>answered 拒绝生成，实测会形成死锁（QA D1）。
            if (countedFailed > 0) {
                log.warn("[interview] 部分轮次评估未完成 id={} failed={}/{}，仍生成报告",
                        interviewId, countedFailed, countedAnswered);
            }

            ReportDocument doc = reports.buildAndSave(interview, job, fresh);
            if (!writer.send("report", doc)) {
                writer.complete();
                return;
            }
            Map<String, Object> done = new LinkedHashMap<>();
            done.put("interviewId", interviewId);
            done.put("status", InterviewStateService.STATUS_FINISHED);
            done.put("cached", false);
            done.put("elapsedMs", System.currentTimeMillis() - start);
            writer.send("done", done);
            writer.complete();
        } catch (Exception e) {
            log.warn("[interview] 报告生成异常 id={} reason={}", interviewId, e.getClass().getSimpleName());
            writer.send("error", errorOf("GRADE_INCOMPLETE", "报告生成未完成，请重试", true, 0, 0));
            writer.complete();
        }
    }

    private Map<String, Object> errorOf(String code, String message, boolean retryable, int graded, int total) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("retryable", retryable);
        error.put("graded", graded);
        error.put("total", total);
        return error;
    }

    // ------------------------------------------------------------------
    // 6. 读取报告
    // ------------------------------------------------------------------

    @Override
    public InterviewReportVO getReport(Long userId, Long id) {
        state.assertRole(UserContext.getRole());
        AiInterview interview = state.loadOwned(userId, id);
        if (!Integer.valueOf(InterviewStateService.STATUS_FINISHED).equals(interview.getStatus())) {
            throw new BusinessException("面试尚未结束，无法查看报告");
        }
        return state.isLegacy(interview) ? reports.legacyOf(interview) : reports.reportOf(interview);
    }

    // ------------------------------------------------------------------
    // 7. 我的面试
    // ------------------------------------------------------------------

    @Override
    public InterviewListVO list(Long userId, int page, int size) {
        state.assertRole(UserContext.getRole());
        int pageNo = Math.max(1, page);
        int pageSize = size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);

        Page<AiInterview> pageObj = new Page<>(pageNo, pageSize);
        LambdaQueryWrapper<AiInterview> wrapper = new LambdaQueryWrapper<AiInterview>()
                .eq(AiInterview::getUserId, userId)
                .orderByDesc(AiInterview::getCreateTime)
                .orderByDesc(AiInterview::getId);
        interviewMapper.selectPage(pageObj, wrapper);
        List<AiInterview> records = pageObj.getRecords();

        // job 与 turnCount 各一次批量查询，禁止在循环里 selectById / selectCount（R12）
        Set<Long> jobIds = new HashSet<>();
        List<Long> interviewIds = new ArrayList<>(records.size());
        for (AiInterview ai : records) {
            if (ai.getJobId() != null) {
                jobIds.add(ai.getJobId());
            }
            interviewIds.add(ai.getId());
        }
        Map<Long, Job> jobMap = new HashMap<>();
        if (!jobIds.isEmpty()) {
            for (Job job : jobMapper.selectBatchIds(jobIds)) {
                jobMap.put(job.getId(), job);
            }
        }
        Map<Long, Integer> turnCountMap = new HashMap<>();
        if (!interviewIds.isEmpty()) {
            for (Map<String, Object> row : interviewMapper.selectTurnCountMap(interviewIds)) {
                Object id = row.get("interviewId");
                Object cnt = row.get("cnt");
                if (id instanceof Number && cnt instanceof Number) {
                    turnCountMap.put(((Number) id).longValue(), ((Number) cnt).intValue());
                }
            }
        }

        List<InterviewListVO.Item> items = new ArrayList<>(records.size());
        for (AiInterview ai : records) {
            Job job = jobMap.get(ai.getJobId());
            items.add(InterviewListVO.Item.builder()
                    .id(ai.getId())
                    .jobId(ai.getJobId())
                    .jobName(job == null ? null : job.getJobName())
                    .companyName(job == null ? null : job.getCompanyName())
                    .status(ai.getStatus())
                    .totalScore(ai.getScore())
                    .techScore(ai.getTechScore())
                    .structureScore(ai.getStructureScore())
                    .matchScore(ai.getMatchScore())
                    .turnCount(turnCountMap.getOrDefault(ai.getId(), 0))
                    .createTime(ai.getCreateTime())
                    .finishTime(ai.getFinishTime())
                    .legacy(state.isLegacy(ai))
                    .build());
        }

        AiInterview latestRow = interviewMapper.selectOne(new LambdaQueryWrapper<AiInterview>()
                .eq(AiInterview::getUserId, userId)
                .orderByDesc(AiInterview::getCreateTime)
                .orderByDesc(AiInterview::getId)
                .last("limit 1"));
        InterviewListVO.LatestVO latest = null;
        if (latestRow != null) {
            Job latestJob = jobMapper.selectById(latestRow.getJobId());
            latest = InterviewListVO.LatestVO.builder()
                    .id(latestRow.getId())
                    .jobName(latestJob == null ? null : latestJob.getJobName())
                    .status(latestRow.getStatus())
                    .createTime(latestRow.getCreateTime() == null
                            ? null : latestRow.getCreateTime().format(TIME_FMT))
                    .finishTime(latestRow.getFinishTime())
                    .build();
        }

        // 最高分与「那场的岗位名」必须同源：一次查询拿到 score + jobId，不猜
        BigDecimal bestScore = null;
        String bestJobName = null;
        Map<String, Object> best = interviewMapper.selectBest(userId);
        if (best != null && best.get("score") != null) {
            Object score = best.get("score");
            bestScore = score instanceof BigDecimal ? (BigDecimal) score : new BigDecimal(score.toString());
            Object bestJobId = best.get("jobId");
            if (bestJobId instanceof Number) {
                long jobId = ((Number) bestJobId).longValue();
                Job job = jobMap.get(jobId);
                if (job == null) {
                    job = jobMapper.selectById(jobId);
                }
                bestJobName = job == null ? null : job.getJobName();
            }
        }

        return InterviewListVO.builder()
                .total(pageObj.getTotal())
                .bestScore(bestScore)
                .bestJobName(bestJobName)
                .latest(latest)
                .items(items)
                .build();
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private InterviewDetailVO.TurnVO toTurnVO(AiInterviewTurn t) {
        return InterviewDetailVO.TurnVO.builder()
                .seq(t.getSeq())
                .topic(t.getTopic())
                .topicLabel(InterviewTopic.labelOf(t.getTopic()))
                .isFollowup(t.getParentSeq() != null)
                .question(t.getQuestion())
                .answer(t.getAnswer())
                .answerChars(t.getAnswerChars())
                .voided(Integer.valueOf(1).equals(t.getVoided()))
                .askedAt(t.getCreateTime())
                .aiReply(t.getAiReply())
                .build();
    }

    /**
     * 准备阶段的产物：已落库的轮次 + 推流需要的元信息。
     *
     * @param turn           已落库的轮次
     * @param fallbackUsed   是否来自备用题库
     * @param resumed        是否命中「原样返回未答轮次」
     * @param elapsedMs      模型调用耗时
     * @param model          使用的模型名
     * @param followupReason 追问原因
     */
    private record PreparedQuestion(AiInterviewTurn turn, boolean fallbackUsed, boolean resumed,
                                    long elapsedMs, String model, String followupReason) {
    }
}
