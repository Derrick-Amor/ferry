package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.vo.ChapterVO;
import seb.vo.CourseDetailVO;
import seb.vo.CourseEditVO;
import seb.vo.CourseProgressVO;
import seb.vo.CourseStudyVO;
import seb.vo.CourseVO;
import seb.dto.CourseApplyDTO;
import seb.dto.CourseQuery;
import seb.dto.StudyProgressDTO;
import seb.entity.Apply;
import seb.entity.Course;
import seb.entity.CourseChapter;
import seb.entity.CourseCollect;
import seb.entity.CourseTag;
import seb.entity.OrderItem;
import seb.entity.Orders;
import seb.entity.StudyChapterProgress;
import seb.entity.StudyRecord;
import seb.entity.User;
import seb.entity.UserCourse;
import seb.mapper.ApplyMapper;
import seb.mapper.CourseChapterMapper;
import seb.mapper.CourseCollectMapper;
import seb.mapper.CourseMapper;
import seb.mapper.OrderItemMapper;
import seb.mapper.OrdersMapper;
import seb.mapper.StudyChapterProgressMapper;
import seb.mapper.StudyRecordMapper;
import seb.mapper.UserCourseMapper;
import seb.mapper.UserMapper;
import seb.service.CourseService;
import seb.service.EnrollmentService;
import seb.service.ProgressService;
import seb.service.TagService;

import jakarta.annotation.Resource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link CourseService} 的实现。
 */
@Service
public class CourseServiceImpl extends ServiceImpl<CourseMapper, Course> implements CourseService {

    /** 列表缓存的命名空间，与岗位分开，互不牵连 */
    private static final String CACHE_NS = "course";

    @Resource private ListCache listCache;
    @Resource private CourseChapterMapper courseChapterMapper;
    @Resource private CourseCollectMapper courseCollectMapper;
    @Resource private StudyRecordMapper studyRecordMapper;
    @Resource private ApplyMapper applyMapper;
    @Resource private UserMapper userMapper;
    @Resource private OrdersMapper ordersMapper;
    @Resource private OrderItemMapper orderItemMapper;
    @Resource private UserCourseMapper userCourseMapper;
    @Resource private StudyChapterProgressMapper scpMapper;
    @Resource private EnrollmentService enrollmentService;
    @Resource private ProgressService progressService;
    @Resource private TagService tagService;
    /** 课程修改快照的序列化 / 反序列化（V8，Spring Boot 已提供 Bean） */
    @Resource private ObjectMapper objectMapper;

    @Override
    public PageResult<CourseVO> pageQuery(CourseQuery query) {
        // 列表 + total 一起缓存：一次翻页两条 SQL（COUNT + LIMIT），
        // 只缓存其中一条等于白省，还多一个不一致窗口。详见 ListCache 的类注释。
        String fingerprint = listCache.fingerprint(query);
        PageResult<CourseVO> cached = listCache.get(CACHE_NS, fingerprint, CourseVO.class);
        if (cached != null) {
            // 命中缓存也要补：缓存里存的是 purchased/enrolled=null 的公共版本，
            // 每人的学习权不同。这里拿到的是 JSON 反序列化出来的新对象（不是共享实例），
            // 就地改不会污染缓存。
            fillOwnership(cached.getList());
            return cached;
        }

        LambdaQueryWrapper<Course> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Course::getStatus, 1);
        // V4 起支持软删：已删除的课只对「已购学员的详情」放行，公开列表一律不出现。
        wrapper.eq(Course::getDeleted, 0);
        if (query.getCourseType() != null) wrapper.eq(Course::getCourseType, query.getCourseType());
        // A-T1-5：筛选必须走 course_tag，不能再看旧单值列。
        // 只在旧字段有值、新标签为空的课「不返回」，证明查询用的是新载体。
        // 参数化写法（{0}）而不是拼字符串：标签值来自前端，拼进去就是注入面。
        if (StrUtil.isNotBlank(query.getTechSystem())) {
            wrapper.apply("`id` IN (SELECT `course_id` FROM `course_tag` "
                    + "WHERE `tag_type` = 'system' AND `tag_value` = {0})", query.getTechSystem().trim());
        }
        if (StrUtil.isNotBlank(query.getTechDirection())) {
            wrapper.apply("`id` IN (SELECT `course_id` FROM `course_tag` "
                    + "WHERE `tag_type` = 'direction' AND `tag_value` = {0})", query.getTechDirection().trim());
        }
        if (StrUtil.isNotBlank(query.getCourseLevel())) wrapper.eq(Course::getCourseLevel, query.getCourseLevel());
        if (query.getIsFree() != null) wrapper.eq(Course::getIsFree, query.getIsFree());
        if (StrUtil.isNotBlank(query.getKeyword())) {
            wrapper.and(w -> w.like(Course::getCourseName, query.getKeyword())
                    .or().like(Course::getTeacherName, query.getKeyword()));
        }
        boolean asc = "asc".equalsIgnoreCase(query.getOrder());
        String sortBy = query.getSortBy();
        if ("enroll".equals(sortBy)) {
            wrapper.orderBy(true, asc, Course::getEnrollCount);
        } else if ("rating".equals(sortBy)) {
            wrapper.orderBy(true, asc, Course::getRating);
        } else {
            wrapper.orderBy(true, asc, Course::getListTime);
        }
        Page<Course> page = this.page(new Page<>(query.getPage(), query.getSize()), wrapper);
        PageResult<CourseVO> result = new PageResult<>(
                page.getRecords().stream().map(CourseVO::of).toList(), page.getTotal());
        // 标签是课程自身的数据（与用户无关），可以和安全地进缓存；
        // 必须放在 listCache.put 之前，否则第一页命中缓存时标签为空。
        fillTags(result.getList());
        // 先入缓存再补个性化字段：缓存的是「与用户无关」的版本（purchased/enrolled=null），
        // 补填放在 put 之后，A 的学习权状态就不会被写进公共缓存再发给 B。
        listCache.put(CACHE_NS, fingerprint, result);
        fillOwnership(result.getList());
        return result;
    }

    @Override
    public CourseDetailVO detail(Long id) {
        Course course = this.getById(id);
        if (course == null) throw new BusinessException("课程不存在或已下架");
        Long userId = UserContext.getUserId();
        boolean canStudy = enrollmentService.canStudy(userId, course);
        boolean deleted = course.getDeleted() != null && course.getDeleted() == 1;
        boolean online = course.getStatus() != null && course.getStatus() == 1;
        // 已购/作者仍能看已停开、已下架课程的详情（他说「我的课凭空没了」就是这么来的），
        // 但前端必须按 deleted/status 把「去学习」按钮置灰；没学习权的人一律看不到。
        //
        // 这里不能用 canStudy 判可见：它对免费课恒 true（免费课无需购买即可学），
        // 会让任何登录用户看到已下架/已删除的免费课，与 A-A2-1「未购访问 code≠200」矛盾。
        // 下架后的可见性只认两件事：真的买过（user_course 有行）或是课程作者本人。
        boolean owns = enrollmentService.isEnrolled(userId, id)
                || (userId != null && course.getTeacherId() != null && course.getTeacherId().equals(userId));
        if ((!online || deleted) && !owns) {
            throw new BusinessException("课程不存在或已下架");
        }
        List<CourseChapter> chapters = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, id)
                        .orderByAsc(CourseChapter::getSortNo));
        CourseDetailVO vo = new CourseDetailVO();
        // 课程 VO 里也带一份 purchased：前端有的地方读 detail.purchased、有的直接读
        // detail.course.purchased，两处给同一个值，免得出现「外层说已购、内层说没有」。
        vo.setCourse(CourseVO.of(course, canStudy));
        fillTags(List.of(vo.getCourse()));
        // 详情页只展示章节标题/类型/时长；正文与附件只允许在学习接口返回，
        // 否则没买课的人也能从公开详情接口拿到全文。
        vo.setChapters(chapters.stream().map(ChapterVO::of).peek(c -> {
            c.setContent(null);
            c.setFileUrl(null);
            c.setFileName(null);
            c.setFileSize(null);
        }).toList());
        vo.setPurchased(canStudy);
        // 收藏按钮要能显示当前状态：只给「收藏」两个字，用户点完不知道是收进去了还是取消了
        Long collectedCount = userId == null ? null : courseCollectMapper.selectCount(
                new LambdaQueryWrapper<CourseCollect>()
                        .eq(CourseCollect::getUserId, userId)
                        .eq(CourseCollect::getCourseId, id));
        vo.setCollected(collectedCount != null && collectedCount > 0);
        return vo;
    }

    @Override
    public void collect(Long userId, Long courseId) {
        // 先确认课程真的存在：不校验的话随便传个 id 也能往 course_collect 写进去，
        // 收藏表会攒下一批指向不存在课程的脏行。
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        CourseCollect exist = courseCollectMapper.selectOne(
                new LambdaQueryWrapper<CourseCollect>()
                        .eq(CourseCollect::getUserId, userId)
                        .eq(CourseCollect::getCourseId, courseId));
        if (exist != null) {
            courseCollectMapper.deleteById(exist.getId());
        } else {
            CourseCollect c = new CourseCollect();
            c.setUserId(userId);
            c.setCourseId(courseId);
            courseCollectMapper.insert(c);
        }
    }

    @Override
    public List<CourseVO> myCollections(Long userId) {
        List<CourseCollect> collects = courseCollectMapper.selectList(
                new LambdaQueryWrapper<CourseCollect>()
                        .eq(CourseCollect::getUserId, userId)
                        .orderByDesc(CourseCollect::getCreateTime));
        if (collects == null || collects.isEmpty()) return new ArrayList<>();
        // listByIds 出来的是主键序，收藏页要的是「最近收藏在前」，按收藏顺序重排
        List<Long> courseIds = collects.stream().map(CourseCollect::getCourseId).toList();
        Map<Long, CourseVO> byId = this.listByIds(courseIds).stream()
                .map(CourseVO::of)
                .collect(Collectors.toMap(CourseVO::getId, v -> v));
        List<CourseVO> result = new ArrayList<>();
        for (Long id : courseIds) {
            CourseVO vo = byId.get(id);
            if (vo != null) result.add(vo);
        }
        // QA 指出：收藏页以前 purchased 恒 null，买过的课也显示「立即购买」。
        // 这里与列表页用同一套批量填充，字段口径一致。
        fillOwnership(result);
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CourseStudyVO study(Long userId, Long courseId) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        // 软删 = 管理员已把课程从平台移除，已购学员保留详情与学习记录，但不能再继续学习。
        // 前端 MyCourse 早就按 deleted 禁用了「去学习」，后端不拦会形成「界面说不能学、直链能学」。
        if (course.getDeleted() != null && course.getDeleted() == 1) {
            throw new BusinessException("课程已停开，学习记录已保留");
        }
        // 作者可以预览自己待审 / 已下架的课程：详情页对作者已放行（canStudy 认作者），
        // 这里再拦「已下架」会让「继续学习」按钮点进去就报错，前后口径不一致。
        boolean owner = userId != null && course.getTeacherId() != null && course.getTeacherId().equals(userId);
        if ((course.getStatus() == null || course.getStatus() != 1) && !owner) {
            throw new BusinessException("课程已下架");
        }
        if (!canStudy(userId, course)) throw new BusinessException("请先购买该课程");

        // 免费课「首次进入学习」即开通学习权（PRD §5.1）。
        // 只在「免费 && 目前没有有效学习权」时写：canStudy 对免费课恒 true，
        // 若拿它当条件，每次刷新学习页都会写一次库（UPSERT 幂等，但白白打 SQL）。
        // 已经是 order/grant 来源的人也不该被洗成 free，这是 grantEnroll 的幂等语义保证的。
        if (course.getIsFree() != null && course.getIsFree() == 1 && userId != null
                && !enrollmentService.isEnrolled(userId, courseId)) {
            boolean granted = enrollmentService.grantEnroll(userId, courseId, "free", null, null);
            // A-S2-2：首次开通免费课，报名数必须 +1。计数只能由重算写（禁止 +1），
            // 所以这里补一次重算；再把 course 重读一遍，让本次响应的 enrollCount 也是新值
            // （否则详情页要等下一次刷新才能看到人数变化）。
            if (granted) {
                enrollmentService.recomputeEnrollCount(courseId);
                Course refreshed = this.getById(courseId);
                if (refreshed != null) course = refreshed;
            }
        }

        List<CourseChapter> chapters = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, courseId)
                        .orderByAsc(CourseChapter::getSortNo));
        // 一次查出该用户在这门课下的逐章记录，再在内存里挂到章节 VO 上（不 N+1）
        Map<Long, StudyChapterProgress> progressByChapter = new HashMap<>();
        if (userId != null) {
            List<StudyChapterProgress> rows = scpMapper.selectList(
                    new LambdaQueryWrapper<StudyChapterProgress>()
                            .eq(StudyChapterProgress::getUserId, userId)
                            .eq(StudyChapterProgress::getCourseId, courseId));
            if (rows != null) {
                for (StudyChapterProgress r : rows) progressByChapter.put(r.getChapterId(), r);
            }
        }
        List<ChapterVO> chapterVOs = chapters.stream().map(c -> {
            ChapterVO v = ChapterVO.of(c);
            StudyChapterProgress p = progressByChapter.get(c.getId());
            if (p != null) {
                v.setCompleted(p.getCompleted() != null && p.getCompleted() == 1);
                v.setMaxPosition(p.getMaxPosition() != null ? p.getMaxPosition() : 0);
            }
            return v;
        }).toList();

        StudyRecord record = studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId));
        CourseStudyVO vo = new CourseStudyVO();
        vo.setCourse(CourseVO.of(course, Boolean.TRUE));
        vo.setChapters(chapterVOs);
        vo.setProgress(record != null && record.getProgress() != null
                ? record.getProgress() : BigDecimal.ZERO);
        vo.setChapterId(record != null ? record.getChapterId() : null);
        vo.setCompletedChapters((int) chapterVOs.stream().filter(v -> Boolean.TRUE.equals(v.getCompleted())).count());
        vo.setTotalChapters(chapters.size());
        return vo;
    }

    @Override
    public List<CourseVO> myCourses(Long userId) {
        if (userId == null) return new ArrayList<>();
        // B2 起「我的课程」的真相源是 user_course，不再扫订单：
        // 免费课开通、管理员授予、迁移回填这些非订单路径以前全都会漏。
        List<UserCourse> grants = userCourseMapper.selectList(
                new LambdaQueryWrapper<UserCourse>()
                        .eq(UserCourse::getUserId, userId)
                        .eq(UserCourse::getDeleted, 0));
        if (grants == null || grants.isEmpty()) return new ArrayList<>();

        // 一行 = 一份学习权；「获得时间」= 该行最早一次获得的 create_time。
        // 复活式写入不会插新行，所以同一门课最多一行，这里只是防御性 merge。
        Map<Long, LocalDateTime> acquiredAt = new HashMap<>();
        for (UserCourse uc : grants) {
            if (uc.getCreateTime() != null) {
                acquiredAt.merge(uc.getCourseId(), uc.getCreateTime(), (a, b) -> a.isBefore(b) ? a : b);
            } else {
                acquiredAt.putIfAbsent(uc.getCourseId(), LocalDateTime.now());
            }
        }
        if (acquiredAt.isEmpty()) return new ArrayList<>();

        // 刻意不过滤 status / deleted：下架或停开的课，已购学员仍要看见（A-3），
        // 由前端按 status/deleted 把「去学习」置灰。
        List<Course> courses = this.list(new LambdaQueryWrapper<Course>()
                .in(Course::getId, acquiredAt.keySet()));
        List<Course> sorted = new ArrayList<>(courses);
        sorted.sort((a, b) -> {
            boolean aOk = a.getStatus() != null && a.getStatus() == 1;
            boolean bOk = b.getStatus() != null && b.getStatus() == 1;
            if (aOk != bOk) return aOk ? -1 : 1;
            LocalDateTime ta = acquiredAt.get(a.getId());
            LocalDateTime tb = acquiredAt.get(b.getId());
            if (ta == null && tb == null) return 0;
            if (ta == null) return 1;
            if (tb == null) return -1;
            return tb.compareTo(ta);
        });
        // 这一页的每一门课都有学习权：purchased / enrolled 都填 true
        List<CourseVO> result = sorted.stream().map(c -> {
            CourseVO v = CourseVO.of(c, Boolean.TRUE);
            v.setEnrolled(Boolean.TRUE);
            return v;
        }).toList();
        fillTags(result);
        return result;
    }

    /**
     * 我发布的课程：按 {@code teacher_id} 查，四种状态全返回。
     *
     * <p>刻意不筛 status：申请人的视角需要看到「待审核 / 已驳回」，
     * 这两种状态在学员侧列表里是不展示的，但在这里必须可见，否则提交完就石沉大海。
     */
    @Override
    public List<CourseVO> myPublished(Long userId) {
        if (userId == null) return new ArrayList<>();
        List<Course> courses = this.list(new LambdaQueryWrapper<Course>()
                .eq(Course::getTeacherId, userId)
                .orderByDesc(Course::getCreateTime));
        if (courses == null || courses.isEmpty()) return new ArrayList<>();
        List<CourseVO> result = courses.stream().map(CourseVO::of).toList();
        fillTags(result);
        // 讲师自己发布的课也要带 purchased：否则「我发布的课程」里自己已购的课
        // 会显示成「立即购买」，与收藏页是同一个洞（QA 指出）。
        fillOwnership(result);
        return result;
    }

    /**
     * 上报学习进度（旧版接口，保留兼容）。
     *
     * <p>B2 的兼容规则（T-B2-14）：有逐章记录 → 用「已完成章节数 / 总章节数」重算；
     * 无逐章记录（老学员）→ **保留旧 progress**，不归零、不按前端传的百分比覆盖。
     *
     * <p>免费课的 {@code enroll_count + 1} 已删除：报名数现在由 {@code user_course} 承载，
     * 由 {@code grantEnroll} 写一行、再调 {@code recomputeEnrollCount} 重算，
     * 这里再加一次就成了双重计数。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveProgress(Long userId, StudyProgressDTO dto) {
        Course course = this.getById(dto.getCourseId());
        if (course == null) throw new BusinessException("课程不存在");
        Long courseId = dto.getCourseId();

        // 有没有逐章记录，决定用「重算值」还是「老 progress」。
        // 不能只看 completed 数：学员上报了第 1 章 50%（还没完成）时已经有逐章记录，
        // 此时若按老 progress 保留，会与新口径打架。
        Long scpRows = userId == null ? 0L : scpMapper.selectCount(
                new LambdaQueryWrapper<StudyChapterProgress>()
                        .eq(StudyChapterProgress::getUserId, userId)
                        .eq(StudyChapterProgress::getCourseId, courseId));
        boolean hasChapterRows = scpRows != null && scpRows > 0;
        if (hasChapterRows) {
            // 重算自己会 upsert study_record（progress / last_time / finish_time 都由它负责），
            // 这里只补「最后学习章节」这一个它不管的字段，避免同一次请求对同一行写两次。
            progressService.recomputeCourseProgress(userId, courseId);
            if (dto.getChapterId() != null) {
                studyRecordMapper.update(null, new LambdaUpdateWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId)
                        .set(StudyRecord::getChapterId, dto.getChapterId()));
            }
            return;
        }

        StudyRecord record = studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId));
        BigDecimal legacyProgress = record != null && record.getProgress() != null
                ? record.getProgress()
                : (dto.getProgress() != null ? dto.getProgress() : BigDecimal.ZERO);
        if (record == null) {
            record = new StudyRecord();
            record.setUserId(userId);
            record.setCourseId(courseId);
            record.setProgress(legacyProgress);
        } else {
            // 老学员：保留旧进度，不按前端传的百分比覆盖（B2 兼容规则）
            record.setProgress(legacyProgress);
        }
        record.setChapterId(dto.getChapterId());
        record.setLastTime(LocalDateTime.now());
        // 学完时间只写一次：讲师加章节后 progress 可能回落到 66.67，事实不回退
        if (record.getProgress() != null
                && record.getProgress().compareTo(BigDecimal.valueOf(100)) >= 0
                && record.getFinishTime() == null) {
            record.setFinishTime(LocalDateTime.now());
        }
        if (record.getId() == null) {
            studyRecordMapper.insert(record);
        } else {
            studyRecordMapper.updateById(record);
        }
    }

    /**
     * 「我的学习进度」汇总（契约 N09）。
     *
     * <p>没学习记录时仍返回完整 VO（progress=0、completed=0、total=真实章节数、
     * chapters 空列表），不返回 null 也不抛异常——前端不必为「第一次进来」单独画一套空态。
     */
    @Override
    public CourseProgressVO courseProgress(Long userId, Long courseId) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        if (!enrollmentService.canStudy(userId, course)) {
            throw new BusinessException("请先获得该课程的学习权");
        }
        CourseProgressVO vo = new CourseProgressVO();
        Long total = courseChapterMapper.selectCount(
                new LambdaQueryWrapper<CourseChapter>().eq(CourseChapter::getCourseId, courseId));
        int totalChapters = total == null ? 0 : total.intValue();
        vo.setTotalChapterCount(totalChapters);

        int completedCount = 0;
        List<CourseProgressVO.ChapterProgressItem> items = new ArrayList<>();
        if (userId != null) {
            List<StudyChapterProgress> rows = scpMapper.selectList(
                    new LambdaQueryWrapper<StudyChapterProgress>()
                            .eq(StudyChapterProgress::getUserId, userId)
                            .eq(StudyChapterProgress::getCourseId, courseId));
            if (rows != null) {
                for (StudyChapterProgress r : rows) {
                    boolean done = r.getCompleted() != null && r.getCompleted() == 1;
                    if (done) completedCount++;
                    CourseProgressVO.ChapterProgressItem item = new CourseProgressVO.ChapterProgressItem();
                    item.setChapterId(r.getChapterId());
                    item.setCompleted(done);
                    item.setMaxPosition(r.getMaxPosition() != null ? r.getMaxPosition() : 0);
                    item.setDuration(r.getDuration() != null ? r.getDuration() : 0);
                    items.add(item);
                }
            }
        }
        vo.setCompletedChapterCount(completedCount);
        vo.setChapters(items);

        StudyRecord record = userId == null ? null : studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId));
        vo.setProgress(record != null && record.getProgress() != null
                ? record.getProgress() : BigDecimal.ZERO);
        vo.setFinishTime(record != null ? record.getFinishTime() : null);
        return vo;
    }

    /**
     * 讲师申请上架课程：写 course -> 循环写 course_chapter -> 写 apply 申请记录，
     * 三张表必须同生共死，否则会残留「有课程无章节」或「有课程无申请」的脏数据。
     *
     * @return 新建课程的 ID（前端发布成功后要直接跳到该课程的详情/编辑）
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long applyList(Long userId, CourseApplyDTO dto) {
        // 多选标签：技术体系 ≥1、技术方向 ≤3（PRD A-T1-3/4）。
        // 去重后校验，否则「勾了 3 个但其中两个重复」会被误判成 4 个。
        List<String> systems = resolveSystems(dto);
        List<String> directions = resolveDirections(dto);

        Course course = new Course();
        course.setCourseName(dto.getCourseName());
        course.setCourseType(dto.getCourseType() != null ? dto.getCourseType() : 1);
        // 旧单值列继续双写（取第一个），给还没切到 course_tag 的读路径兜底；
        // 新代码一律读 course_tag（CourseVO.techSystems / techDirections）。
        course.setTechSystem(systems.get(0));
        course.setTechDirection(directions.isEmpty() ? null : directions.get(0));
        course.setCourseLevel(dto.getCourseLevel());
        int isFree = dto.getIsFree() != null ? dto.getIsFree() : 0;
        course.setIsFree(isFree);
        // 免费课的 price 一律写 0，不采信前端传来的值：库里留着「免费但价格 199」的记录，
        // 会让列表页显示 ¥199、下单页算 0、报表按价格求和三种口径互相打架。
        // 这是服务端的最终裁定，DTO 上的校验只管「值合不合法」，不管「语义一致」。
        course.setPrice(resolvePrice(dto, isFree));
        course.setCoverImage(dto.getCoverImage());
        course.setDescription(dto.getDescription());
        course.setTeacherId(userId);
        User teacher = userMapper.selectById(userId);
        if (teacher != null) {
            course.setTeacherName(StrUtil.isNotBlank(teacher.getNickname())
                    ? teacher.getNickname() : teacher.getUsername());
        }
        // V5 起 rating 是评价聚合值：新课程没有任何评价，必须落 NULL（不是 0.0），
        // 否则详情页会显示「评分 0.0」，A-S1-6 直接红。
        course.setRating(null);
        course.setReviewCount(0);
        course.setEnrollCount(0);
        course.setStatus(0);
        this.save(course);

        List<CourseChapter> chapters = buildChapters(dto);
        for (CourseChapter chapter : chapters) {
            chapter.setCourseId(course.getId());
            courseChapterMapper.insert(chapter);
        }

        // 标签与课程同生共死：写在同一个事务里，课程回滚标签一起回滚
        tagService.replaceTags(course.getId(), systems, directions);

        saveApply(1, course.getId(), userId, dto.getReason());
        return course.getId();
    }

    @Override
    public CourseEditVO editDetail(Long userId, Long courseId) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        requireOwner(userId, course, "无权编辑该课程");
        List<CourseChapter> chapters = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, courseId)
                        .orderByAsc(CourseChapter::getSortNo));
        CourseEditVO vo = new CourseEditVO();
        vo.setCourse(CourseVO.of(course));
        fillTags(List.of(vo.getCourse()));
        // 编辑接口返回完整章节（含正文 / 附件地址），公开详情接口仍然清空
        vo.setChapters(chapters.stream().map(ChapterVO::of).toList());
        vo.setPendingUpdate(course.getPendingApplyId() != null);
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long submitUpdate(Long userId, Long courseId, CourseApplyDTO dto) {
        // 同一门课程的并发提交必须串行：先锁课程行，再判断有没有待审申请。
        // 只做「查 pending_apply_id → insert」会让两个请求同时判定为空、各插一条
        // apply_type=5；V9 的唯一索引能拦住第二条，但后到的请求会直接报错。
        // 先拿行锁，后到的请求就能读到前一个请求刚写入的 pending_apply_id 并复用。
        Course course = baseMapper.selectOne(new LambdaQueryWrapper<Course>()
                .eq(Course::getId, courseId)
                .last("FOR UPDATE"));
        if (course == null) throw new BusinessException("课程不存在");
        requireOwner(userId, course, "无权修改该课程");
        if (course.getDeleted() != null && course.getDeleted() == 1) {
            throw new BusinessException("课程已删除，无法修改");
        }
        if (course.getStatus() == null || course.getStatus() != 1) {
            throw new BusinessException("只有已上架的课程可以提交修改");
        }
        // 与新建课程同一套校验：保证待审核快照本身是合法的，管理员看到的不是坏数据
        resolveSystems(dto);
        resolveDirections(dto);
        resolvePrice(dto, dto.getIsFree() != null ? dto.getIsFree() : 0);
        buildChapters(dto);

        String payload;
        try {
            payload = objectMapper.writeValueAsString(dto);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "课程修改内容保存失败");
        }

        // 已有待审核修改：复用原申请（覆盖上一次快照），避免同一个课程堆出多条待审记录
        Long applyId = null;
        if (course.getPendingApplyId() != null) {
            Apply pending = applyMapper.selectById(course.getPendingApplyId());
            if (pending != null && pending.getStatus() != null && pending.getStatus() == 0) {
                pending.setReason(dto.getReason());
                applyMapper.updateById(pending);
                applyId = pending.getId();
            }
        }
        if (applyId == null) {
            Apply apply = new Apply();
            apply.setApplyType(5);
            apply.setTargetId(courseId);
            apply.setApplicantId(userId);
            apply.setReason(dto.getReason());
            apply.setStatus(0);
            try {
                applyMapper.insert(apply);
            } catch (DuplicateKeyException e) {
                // V9 唯一索引兜底：正常路径已被行锁串行化，走到这里说明有并发请求
                // 绕过了 pending_apply_id（例如别的写路径），给用户可读提示而不是 500。
                throw new BusinessException("该课程已有待审核的修改申请，请刷新后重试");
            }
            applyId = apply.getId();
        }

        final Long finalApplyId = applyId;
        // updateById 会忽略 null，pending 字段必须用 UpdateWrapper 显式写
        this.update(new LambdaUpdateWrapper<Course>()
                .eq(Course::getId, courseId)
                .set(Course::getPendingPayload, payload)
                .set(Course::getPendingApplyId, finalApplyId));
        return applyId;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyPendingChange(Long courseId) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        // pending_payload 标了 select=false，列表/详情不会白读这份大文本，这里显式取
        String payload = this.baseMapper.selectPendingPayload(courseId);
        if (StrUtil.isBlank(payload)) {
            clearPendingChange(courseId);
            return;
        }
        CourseApplyDTO dto;
        try {
            dto = objectMapper.readValue(payload, CourseApplyDTO.class);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "课程修改快照解析失败，请让讲师重新提交");
        }
        List<String> systems = resolveSystems(dto);
        List<String> directions = resolveDirections(dto);
        int isFree = dto.getIsFree() != null ? dto.getIsFree() : 0;
        BigDecimal price = resolvePrice(dto, isFree);

        this.update(new LambdaUpdateWrapper<Course>()
                .eq(Course::getId, courseId)
                .set(Course::getCourseName, dto.getCourseName())
                .set(Course::getCourseType, dto.getCourseType() != null ? dto.getCourseType() : 1)
                .set(Course::getTechSystem, systems.get(0))
                .set(Course::getTechDirection, directions.isEmpty() ? null : directions.get(0))
                .set(Course::getCourseLevel, dto.getCourseLevel())
                .set(Course::getIsFree, isFree)
                .set(Course::getPrice, price)
                .set(Course::getCoverImage, dto.getCoverImage())
                .set(Course::getDescription, dto.getDescription())
                .set(Course::getPendingPayload, null)
                .set(Course::getPendingApplyId, null));

        tagService.replaceTags(courseId, systems, directions);
        replaceChapters(courseId, buildChapters(dto));
        // 章节集合变了：重算所有学过这门课的人的进度（删掉的章节已清理对应进度行）
        progressService.onChaptersChanged(courseId);
        listCache.invalidate(CACHE_NS);
    }

    @Override
    public void clearPendingChange(Long courseId) {
        this.update(new LambdaUpdateWrapper<Course>()
                .eq(Course::getId, courseId)
                .set(Course::getPendingPayload, null)
                .set(Course::getPendingApplyId, null));
    }

    /** 编辑 / 提交修改都要求「课程确实是当前讲师发布的」。 */
    private void requireOwner(Long userId, Course course, String message) {
        if (userId == null || course.getTeacherId() == null || !course.getTeacherId().equals(userId)) {
            throw new BusinessException(403, message);
        }
    }

    @Override
    public void offline(Long userId, Long courseId, String reason) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        // 归属校验：course.teacher_id 就是发布者。没这一步，任意讲师都能给别人的课程
        // 挂一条待审下架申请，管理员看到的是伪造来源的申请。
        if (course.getTeacherId() == null || !course.getTeacherId().equals(userId)) {
            throw new BusinessException("无权操作该课程");
        }
        saveApply(3, courseId, userId, reason);
    }

    private boolean canStudy(Long userId, Course course) {
        // 委托给唯一入口：免费课 或 已购。B2 换成 user_course 口径时这里不用改。
        return enrollmentService.canStudy(userId, course);
    }

    /**
     * 批量补填 {@code purchased} / {@code enrolled}（A-S5-4 / A-S5-5）。
     *
     * <p><b>两条都不能进列表缓存</b>：缓存是「与用户无关」的公共版本，
     * 本方法固定放在 {@code listCache.put} 之后调用；命中缓存时拿到的是 JSON
     * 反序列化出来的新对象，就地改不会污染缓存（B1 已用「登录态连打两次 → 再匿名打」验过）。
     *
     * <p>不能循环里调 {@code isEnrolled}：B2 起那是一次索引查询/门课，一页 9 门就是 9 条，
     * 而这个接口是 221 条用例里被打得最多的。这里一次查出该用户全部有效学习权，
     * 拿成 Set 再内存比对，与页大小无关；匿名访问直接全 false，连这一次查询都省掉。
     *
     * <p>两个字段语义不同（架构文档 §10，别合并）：
     * {@code enrolled} = {@code user_course} 有行且 {@code deleted=0}；
     * {@code purchased} = 免费课 || {@code enrolled} || 自己发布的课。免费课首访前
     * {@code purchased=true / enrolled=false} 是正常状态，前端按钮看的是 purchased；
     * 讲师自己发布的付费课同理：可学习，但不算报名，所以 enrolled 仍是 false。
     *
     * @param list 当前页的课程视图；为空或 null 时直接返回
     */
    private void fillOwnership(List<CourseVO> list) {
        if (list == null || list.isEmpty()) return;
        Long userId = UserContext.getUserId();
        Set<Long> owned = userId == null ? Set.of() : enrolledCourseIds(userId);
        for (CourseVO vo : list) {
            boolean enrolled = owned.contains(vo.getId());
            boolean free = vo.getIsFree() != null && vo.getIsFree() == 1;
            boolean own = userId != null && vo.getTeacherId() != null && vo.getTeacherId().equals(userId);
            vo.setEnrolled(enrolled);
            vo.setPurchased(free || enrolled || own);
        }
    }

    /**
     * 当前用户拥有有效学习权的全部课程ID（一条 SQL，与课程数量无关）。
     *
     * @param userId 用户ID
     * @return 课程ID集合；没有学习权时返回空集
     */
    private Set<Long> enrolledCourseIds(Long userId) {
        List<UserCourse> grants = userCourseMapper.selectList(
                new LambdaQueryWrapper<UserCourse>()
                        .eq(UserCourse::getUserId, userId)
                        .eq(UserCourse::getDeleted, 0));
        if (grants == null || grants.isEmpty()) return Set.of();
        return grants.stream().map(UserCourse::getCourseId).collect(Collectors.toSet());
    }

    /**
     * 批量补填技术体系 / 技术方向（B3：course_tag 多值）。
     *
     * <p>一次查出本页全部标签再内存分组，避免「每门课查一次」的 N+1。
     * 标签是课程自身数据，与用户无关，可以在列表缓存 put 之前填充。
     *
     * @param list 课程视图列表
     */
    private void fillTags(List<CourseVO> list) {
        if (list == null || list.isEmpty()) return;
        Map<Long, List<CourseTag>> grouped = tagService.groupByCourses(
                list.stream().map(CourseVO::getId).toList());
        for (CourseVO vo : list) {
            List<CourseTag> tags = grouped.getOrDefault(vo.getId(), List.of());
            vo.setTechSystems(tags.stream()
                    .filter(t -> CourseTag.TYPE_SYSTEM.equals(t.getTagType()))
                    .map(CourseTag::getTagValue).toList());
            vo.setTechDirections(tags.stream()
                    .filter(t -> CourseTag.TYPE_DIRECTION.equals(t.getTagType()))
                    .map(CourseTag::getTagValue).toList());
        }
    }

    /** 去空、去重、保序：用户勾选顺序就是展示顺序，重复值不能落两行（A-T1-6）。 */
    private List<String> normalizeTags(List<String> values) {
        if (values == null || values.isEmpty()) return List.of();
        return values.stream()
                .filter(StrUtil::isNotBlank)
                .map(String::trim)
                .distinct()
                .toList();
    }

    /** 技术体系：新数组优先，兼容旧单值字段；至少 1 个。 */
    private List<String> resolveSystems(CourseApplyDTO dto) {
        List<String> systems = normalizeTags(dto.getTechSystems());
        if (systems.isEmpty() && StrUtil.isNotBlank(dto.getTechSystem())) {
            // 旧调用方只传单值字段：兼容成「只选了一个标签」
            systems = List.of(dto.getTechSystem().trim());
        }
        if (systems.isEmpty()) throw new BusinessException("请至少选择一个技术体系");
        return systems;
    }

    /** 技术方向：新数组优先，兼容旧单值字段；最多 3 个。 */
    private List<String> resolveDirections(CourseApplyDTO dto) {
        List<String> directions = normalizeTags(dto.getTechDirections());
        if (directions.isEmpty() && StrUtil.isNotBlank(dto.getTechDirection())) {
            directions = List.of(dto.getTechDirection().trim());
        }
        if (directions.size() > 3) throw new BusinessException("技术方向最多 3 个");
        return directions;
    }

    /**
     * 价格口径（A-X3-3）：免费课一律 0；付费课必须大于 0。
     *
     * <p>付费课价格 0 能一路写进库，下单时就是一笔 0 元订单——与 B1 修掉的
     * 「免费课 0 元下单」是同一种脏数据，只是换了个入口。
     */
    private BigDecimal resolvePrice(CourseApplyDTO dto, int isFree) {
        if (isFree == 1) return BigDecimal.ZERO;
        BigDecimal price = dto.getPrice();
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException("付费课程价格必须大于 0");
        }
        return price;
    }

    /**
     * 校验并构建章节实体（不落库）。
     *
     * <p>新建课程与「审核通过修改」共用同一份逻辑，避免两处校验各自演化：
     * 视频必须有地址与时长、图文必须有正文、图片/附件必须有合法文件地址。
     *
     * @param dto 课程申请 / 修改内容
     * @return 章节实体（未设置 courseId，由调用方补）
     */
    private List<CourseChapter> buildChapters(CourseApplyDTO dto) {
        List<CourseChapter> result = new ArrayList<>();
        if (dto.getChapters() == null) return result;
        int sortNo = 1;
        for (CourseApplyDTO.ChapterItem ch : dto.getChapters()) {
            if (StrUtil.isBlank(ch.getChapterName())) continue;
            // 兼容旧调用方：没传 contentType 时按「有视频地址即视频，否则图文」推断；
            // 推断出来的图文不强制要求正文，避免历史用例 / 旧客户端突然 400。
            boolean explicitType = ch.getContentType() != null;
            int type = explicitType ? ch.getContentType()
                    : (StrUtil.isBlank(ch.getVideoUrl()) ? 2 : 1);
            Integer duration = ch.getDuration();
            if (type == 1) {
                if (StrUtil.isBlank(ch.getVideoUrl())) {
                    throw new BusinessException("视频章节请先上传视频");
                }
                requireAllowedVideo(ch.getVideoUrl());
                if (duration == null || duration < 1) {
                    throw new BusinessException("视频章节请填写时长");
                }
                // 前端用 <video> 读到真实时长后随表单提交；差超过 5 秒说明选错了文件
                if (ch.getVideoDuration() != null
                        && Math.abs(duration - ch.getVideoDuration()) > 5) {
                    throw new BusinessException("章节时长与视频实际时长不一致，请重新填写章节时长");
                }
            } else {
                if (explicitType && type == 2 && StrUtil.isBlank(ch.getContent())) {
                    throw new BusinessException("图文章节请填写正文");
                }
                if (explicitType && type == 3 && StrUtil.isBlank(ch.getFileUrl())) {
                    throw new BusinessException("图片章节请先上传图片");
                }
                if (explicitType && type == 4 && StrUtil.isBlank(ch.getFileUrl())) {
                    throw new BusinessException("附件章节请先上传附件");
                }
                if (type >= 3) requireAllowedFile(ch.getFileUrl(), type);
                // 非视频章节没有播放时长，完成由学员在正文末尾手动标记
                duration = 0;
            }
            CourseChapter chapter = new CourseChapter();
            chapter.setChapterName(ch.getChapterName());
            chapter.setContentType(type);
            chapter.setVideoUrl(type == 1 ? ch.getVideoUrl() : null);
            chapter.setContent(type == 2 && StrUtil.isNotBlank(ch.getContent())
                    ? ch.getContent().trim() : null);
            chapter.setFileUrl(type >= 3 ? ch.getFileUrl() : null);
            chapter.setFileName(type >= 3 ? ch.getFileName() : null);
            chapter.setFileSize(type >= 3 ? ch.getFileSize() : null);
            chapter.setDuration(duration != null ? duration : 0);
            chapter.setSortNo(sortNo++);
            result.add(chapter);
        }
        return result;
    }

    /**
     * 用新章节覆盖旧章节：按顺序原地更新，尽量保留 chapter.id。
     *
     * <p>为什么不一删了之：{@code study_chapter_progress} 以 chapter_id 记录学习进度，
     * 全删会让所有学员的进度归零。按位置更新能保住「同一个位置还是同一章」的进度；
     * 新内容少了的尾部章节会删除，并同步清掉这些章节的进度行，避免
     * {@code countCompleted} 把已不存在的章节算进课程进度。
     */
    private void replaceChapters(Long courseId, List<CourseChapter> chapters) {
        List<CourseChapter> old = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, courseId)
                        .orderByAsc(CourseChapter::getSortNo));
        Set<Long> kept = new HashSet<>();
        for (int i = 0; i < chapters.size(); i++) {
            CourseChapter ch = chapters.get(i);
            ch.setCourseId(courseId);
            ch.setSortNo(i + 1);
            if (i < old.size()) {
                Long chapterId = old.get(i).getId();
                kept.add(chapterId);
                // updateById 会忽略 null：类型变化时要清空旧字段（视频→图文等），必须显式 set
                courseChapterMapper.update(null, new LambdaUpdateWrapper<CourseChapter>()
                        .eq(CourseChapter::getId, chapterId)
                        .set(CourseChapter::getChapterName, ch.getChapterName())
                        .set(CourseChapter::getContentType, ch.getContentType())
                        .set(CourseChapter::getVideoUrl, ch.getVideoUrl())
                        .set(CourseChapter::getContent, ch.getContent())
                        .set(CourseChapter::getFileUrl, ch.getFileUrl())
                        .set(CourseChapter::getFileName, ch.getFileName())
                        .set(CourseChapter::getFileSize, ch.getFileSize())
                        .set(CourseChapter::getDuration, ch.getDuration())
                        .set(CourseChapter::getSortNo, ch.getSortNo()));
            } else {
                ch.setId(null);
                courseChapterMapper.insert(ch);
            }
        }
        for (CourseChapter oldChapter : old) {
            if (kept.contains(oldChapter.getId())) continue;
            courseChapterMapper.deleteById(oldChapter.getId());
            scpMapper.delete(new LambdaQueryWrapper<StudyChapterProgress>()
                    .eq(StudyChapterProgress::getCourseId, courseId)
                    .eq(StudyChapterProgress::getChapterId, oldChapter.getId()));
        }
    }

    /**
     * 视频地址白名单（T-3 / A-T3-4）：{@code /uploads/} 相对路径或 http(s)，且扩展名是 mp4/webm/ogg。
     *
     * <p>必须允许 {@code /uploads/} 相对路径：库里 37 个章节全是这种写法（PRD §5 决策 11），
     * 收严成「只允许 http(s)」会让现有章节在编辑保存时全部不可用。
     */
    private void requireAllowedVideo(String videoUrl) {
        if (StrUtil.isBlank(videoUrl)) return;
        String url = videoUrl.trim().toLowerCase();
        boolean allowedPrefix = url.startsWith("/uploads/")
                || url.startsWith("https://") || url.startsWith("http://");
        boolean allowedExt = url.endsWith(".mp4") || url.endsWith(".webm") || url.endsWith(".ogg");
        if (!allowedPrefix || !allowedExt) {
            throw new BusinessException("视频地址仅支持 mp4、webm、ogg 格式，且必须是 http(s) 或 /uploads/ 路径");
        }
    }

    /**
     * 图片/附件地址白名单：{@code /uploads/} 相对路径或 http(s)，扩展名按类型收口。
     *
     * <p>不做内容嗅探：上传接口已经校验过 magic bytes，这里只防「手填一个外链」把
     * 学习页变成任意文件下载器。
     */
    private void requireAllowedFile(String fileUrl, int type) {
        if (StrUtil.isBlank(fileUrl)) return;
        String url = fileUrl.trim().toLowerCase();
        boolean allowedPrefix = url.startsWith("/uploads/")
                || url.startsWith("https://") || url.startsWith("http://");
        boolean allowedExt;
        if (type == 3) {
            allowedExt = url.endsWith(".jpg") || url.endsWith(".jpeg") || url.endsWith(".png")
                    || url.endsWith(".webp") || url.endsWith(".gif");
        } else {
            allowedExt = url.endsWith(".pdf") || url.endsWith(".doc") || url.endsWith(".docx")
                    || url.endsWith(".ppt") || url.endsWith(".pptx")
                    || url.endsWith(".xls") || url.endsWith(".xlsx")
                    || url.endsWith(".zip") || url.endsWith(".txt") || url.endsWith(".md");
        }
        if (!allowedPrefix || !allowedExt) {
            throw new BusinessException(type == 3
                    ? "图片仅支持 JPG、PNG、WebP、GIF"
                    : "附件仅支持 PDF、Word、PPT、Excel、ZIP、TXT、MD");
        }
    }

    private void saveApply(int type, Long targetId, Long applicantId, String reason) {
        Apply apply = new Apply();
        apply.setApplyType(type);
        apply.setTargetId(targetId);
        apply.setApplicantId(applicantId);
        apply.setReason(reason);
        apply.setStatus(0);
        applyMapper.insert(apply);
    }
}
