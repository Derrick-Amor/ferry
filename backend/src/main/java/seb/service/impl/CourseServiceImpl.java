package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.auth.UserContext;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.vo.ChapterVO;
import seb.vo.CourseDetailVO;
import seb.vo.CourseStudyVO;
import seb.vo.CourseVO;
import seb.dto.CourseApplyDTO;
import seb.dto.CourseQuery;
import seb.dto.StudyProgressDTO;
import seb.entity.Apply;
import seb.entity.Course;
import seb.entity.CourseChapter;
import seb.entity.CourseCollect;
import seb.entity.OrderItem;
import seb.entity.Orders;
import seb.entity.StudyRecord;
import seb.entity.User;
import seb.mapper.ApplyMapper;
import seb.mapper.CourseChapterMapper;
import seb.mapper.CourseCollectMapper;
import seb.mapper.CourseMapper;
import seb.mapper.OrderItemMapper;
import seb.mapper.OrdersMapper;
import seb.mapper.StudyRecordMapper;
import seb.mapper.UserMapper;
import seb.service.CourseService;

import jakarta.annotation.Resource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    @Override
    public PageResult<CourseVO> pageQuery(CourseQuery query) {
        // 列表 + total 一起缓存：一次翻页两条 SQL（COUNT + LIMIT），
        // 只缓存其中一条等于白省，还多一个不一致窗口。详见 ListCache 的类注释。
        String fingerprint = listCache.fingerprint(query);
        PageResult<CourseVO> cached = listCache.get(CACHE_NS, fingerprint, CourseVO.class);
        if (cached != null) {
            return cached;
        }

        LambdaQueryWrapper<Course> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Course::getStatus, 1);
        if (query.getCourseType() != null) wrapper.eq(Course::getCourseType, query.getCourseType());
        if (StrUtil.isNotBlank(query.getTechSystem())) wrapper.eq(Course::getTechSystem, query.getTechSystem());
        if (StrUtil.isNotBlank(query.getTechDirection())) wrapper.eq(Course::getTechDirection, query.getTechDirection());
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
        listCache.put(CACHE_NS, fingerprint, result);
        return result;
    }

    @Override
    public CourseDetailVO detail(Long id) {
        Course course = this.getById(id);
        if (course == null || course.getStatus() != 1) throw new BusinessException("课程不存在或已下架");
        List<CourseChapter> chapters = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, id)
                        .orderByAsc(CourseChapter::getSortNo));
        CourseDetailVO vo = new CourseDetailVO();
        vo.setCourse(CourseVO.of(course));
        vo.setChapters(chapters.stream().map(ChapterVO::of).toList());
        vo.setPurchased(canStudy(UserContext.getUserId(), course));
        // 收藏按钮要能显示当前状态：只给「收藏」两个字，用户点完不知道是收进去了还是取消了
        Long userId = UserContext.getUserId();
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
        return result;
    }

    @Override
    public CourseStudyVO study(Long userId, Long courseId) {
        Course course = this.getById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        if (course.getStatus() == null || course.getStatus() != 1) throw new BusinessException("课程已下架");
        if (!canStudy(userId, course)) throw new BusinessException("请先购买该课程");
        List<CourseChapter> chapters = courseChapterMapper.selectList(
                new LambdaQueryWrapper<CourseChapter>()
                        .eq(CourseChapter::getCourseId, courseId)
                        .orderByAsc(CourseChapter::getSortNo));
        StudyRecord record = studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId));
        CourseStudyVO vo = new CourseStudyVO();
        vo.setCourse(CourseVO.of(course));
        vo.setChapters(chapters.stream().map(ChapterVO::of).toList());
        vo.setProgress(record != null ? record.getProgress() : BigDecimal.ZERO);
        vo.setChapterId(record != null ? record.getChapterId() : null);
        return vo;
    }

    @Override
    public List<CourseVO> myCourses(Long userId) {
        List<Orders> orders = ordersMapper.selectList(
                new LambdaQueryWrapper<Orders>()
                        .eq(Orders::getUserId, userId)
                        .eq(Orders::getStatus, 1));
        if (orders == null || orders.isEmpty()) return new ArrayList<>();
        List<Long> orderIds = orders.stream().map(Orders::getId).collect(Collectors.toList());
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds));
        if (items == null || items.isEmpty()) return new ArrayList<>();
        List<Long> courseIds = items.stream().map(OrderItem::getCourseId)
                .distinct().collect(Collectors.toList());
        if (courseIds.isEmpty()) return new ArrayList<>();
        return this.list(new LambdaQueryWrapper<Course>()
                        .in(Course::getId, courseIds)
                        .eq(Course::getStatus, 1))
                .stream().map(CourseVO::of).toList();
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
        return courses.stream().map(CourseVO::of).toList();
    }

    /**
     * 上报学习进度：查后写（upsert）。新建记录时还会累加免费课程的报名人数，
     * 跨 study_record / course 两张表，必须放在同一事务里。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveProgress(Long userId, StudyProgressDTO dto) {
        Course course = this.getById(dto.getCourseId());
        if (course == null) throw new BusinessException("课程不存在");
        StudyRecord record = studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, dto.getCourseId()));
        if (record == null) {
            record = new StudyRecord();
            record.setUserId(userId);
            record.setCourseId(dto.getCourseId());
        }
        record.setChapterId(dto.getChapterId());
        record.setProgress(dto.getProgress() != null ? dto.getProgress() : BigDecimal.ZERO);
        record.setLastTime(LocalDateTime.now());
        if (record.getId() == null) {
            studyRecordMapper.insert(record);
            if (course.getIsFree() != null && course.getIsFree() == 1) {
                course.setEnrollCount((course.getEnrollCount() == null ? 0 : course.getEnrollCount()) + 1);
                this.updateById(course);
            }
        } else {
            studyRecordMapper.updateById(record);
        }
    }

    /**
     * 讲师申请上架课程：写 course -> 循环写 course_chapter -> 写 apply 申请记录，
     * 三张表必须同生共死，否则会残留「有课程无章节」或「有课程无申请」的脏数据。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyList(Long userId, CourseApplyDTO dto) {
        Course course = new Course();
        course.setCourseName(dto.getCourseName());
        course.setCourseType(dto.getCourseType() != null ? dto.getCourseType() : 1);
        course.setTechSystem(dto.getTechSystem());
        course.setTechDirection(dto.getTechDirection());
        course.setCourseLevel(dto.getCourseLevel());
        course.setIsFree(dto.getIsFree() != null ? dto.getIsFree() : 0);
        course.setPrice(dto.getPrice() != null ? dto.getPrice() : BigDecimal.ZERO);
        course.setCoverImage(dto.getCoverImage());
        course.setDescription(dto.getDescription());
        course.setTeacherId(userId);
        User teacher = userMapper.selectById(userId);
        if (teacher != null) {
            course.setTeacherName(StrUtil.isNotBlank(teacher.getNickname())
                    ? teacher.getNickname() : teacher.getUsername());
        }
        course.setRating(BigDecimal.ZERO);
        course.setEnrollCount(0);
        course.setStatus(0);
        this.save(course);

        if (dto.getChapters() != null) {
            int sortNo = 1;
            for (CourseApplyDTO.ChapterItem ch : dto.getChapters()) {
                if (StrUtil.isBlank(ch.getChapterName())) continue;
                CourseChapter chapter = new CourseChapter();
                chapter.setCourseId(course.getId());
                chapter.setChapterName(ch.getChapterName());
                chapter.setDuration(ch.getDuration() != null ? ch.getDuration() : 0);
                chapter.setVideoUrl(ch.getVideoUrl());
                chapter.setSortNo(sortNo++);
                courseChapterMapper.insert(chapter);
            }
        }

        saveApply(1, course.getId(), userId, dto.getReason());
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
        if (course.getIsFree() != null && course.getIsFree() == 1) return true;
        if (userId == null) return false;
        return hasPurchased(userId, course.getId());
    }

    private boolean hasPurchased(Long userId, Long courseId) {
        List<Orders> orders = ordersMapper.selectList(
                new LambdaQueryWrapper<Orders>()
                        .eq(Orders::getUserId, userId)
                        .eq(Orders::getStatus, 1));
        if (orders == null || orders.isEmpty()) return false;
        List<Long> orderIds = orders.stream().map(Orders::getId).collect(Collectors.toList());
        Long count = orderItemMapper.selectCount(
                new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, orderIds)
                        .eq(OrderItem::getCourseId, courseId));
        return count != null && count > 0;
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
