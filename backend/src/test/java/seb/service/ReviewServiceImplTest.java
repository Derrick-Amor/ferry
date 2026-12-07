package seb.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.BusinessException;
import seb.dto.ReviewDTO;
import seb.entity.Course;
import seb.entity.CourseReview;
import seb.entity.User;
import seb.mapper.CourseMapper;
import seb.mapper.CourseReviewMapper;
import seb.mapper.UserMapper;
import seb.service.impl.ReviewServiceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 课程评价（S-1）的单测。
 *
 * <p>重点不是「能不能存一条」，而是三条业务规则：
 * <ol>
 *   <li>一人一课一条：第二次提交走 UPDATE，不插新行；</li>
 *   <li>门槛是「有学习权」而不是「真的买过」——免费课学员也能评；</li>
 *   <li>学员与讲师都能评（2026-12-06 产品决定：讲师拥有完整学生能力），
 *       但讲师不能评自己发布的课；企业 / 管理员不能评。</li>
 * </ol>
 *
 * <p>「5+3 → 4.0、单条 → null」的聚合发生在 {@code CourseReviewMapper} 的
 * {@code UPDATE ... LEFT JOIN} 里，mock 不出真实 SQL；这里只验证「提交后一定会触发聚合」，
 * 真实聚合值由端到端「两条评价 → rating=4.0 / reviewCount=2」覆盖。
 */
class ReviewServiceImplTest {

    private static final Long STUDENT_ID = 5L;
    private static final Long COURSE_ID = 1L;

    private CourseReviewMapper reviewMapper;
    private CourseMapper courseMapper;
    private UserMapper userMapper;
    private EnrollmentService enrollmentService;
    private ReviewServiceImpl service;

    @BeforeEach
    void setUp() {
        reviewMapper = mock(CourseReviewMapper.class);
        courseMapper = mock(CourseMapper.class);
        userMapper = mock(UserMapper.class);
        enrollmentService = mock(EnrollmentService.class);
        service = new ReviewServiceImpl();
        ReflectionTestUtils.setField(service, "reviewMapper", reviewMapper);
        ReflectionTestUtils.setField(service, "courseMapper", courseMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "enrollmentService", enrollmentService);
        ReflectionTestUtils.setField(service, "listCache", mock(seb.common.cache.ListCache.class));

        Course course = new Course();
        course.setId(COURSE_ID);
        course.setIsFree(0);
        when(courseMapper.selectById(COURSE_ID)).thenReturn(course);

        User student = new User();
        student.setId(STUDENT_ID);
        student.setRole(0);
        when(userMapper.selectById(STUDENT_ID)).thenReturn(student);
        when(enrollmentService.canStudy(eq(STUDENT_ID), any())).thenReturn(true);
    }

    @Test
    @DisplayName("首次评价：插入一行并触发评分聚合")
    void firstReviewInsertsAndRefreshesAggregate() {
        when(reviewMapper.selectOne(any(Wrapper.class))).thenReturn(null);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(5);
        dto.setContent("讲得清楚");
        dto.setAnonymous(0);
        service.submit(STUDENT_ID, COURSE_ID, dto);

        ArgumentCaptor<CourseReview> captor = ArgumentCaptor.forClass(CourseReview.class);
        verify(reviewMapper).insert(captor.capture());
        CourseReview saved = captor.getValue();
        assertThat(saved.getUserId()).isEqualTo(STUDENT_ID);
        assertThat(saved.getCourseId()).isEqualTo(COURSE_ID);
        assertThat(saved.getScore()).isEqualTo(5);
        assertThat(saved.getContent()).isEqualTo("讲得清楚");
        assertThat(saved.getDeleted()).isZero();
        verify(reviewMapper).refreshCourseAggregate(COURSE_ID);
    }

    @Test
    @DisplayName("再次评价：更新原行，不插第二行（A-S1-2）")
    void secondReviewUpdatesSameRow() {
        CourseReview exist = new CourseReview();
        exist.setId(99L);
        exist.setUserId(STUDENT_ID);
        exist.setCourseId(COURSE_ID);
        exist.setScore(5);
        when(reviewMapper.selectOne(any(Wrapper.class))).thenReturn(exist);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(3);
        service.submit(STUDENT_ID, COURSE_ID, dto);

        verify(reviewMapper, never()).insert(any(CourseReview.class));
        ArgumentCaptor<CourseReview> captor = ArgumentCaptor.forClass(CourseReview.class);
        verify(reviewMapper).updateById(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(99L);
        assertThat(captor.getValue().getScore()).isEqualTo(3);
        verify(reviewMapper).refreshCourseAggregate(COURSE_ID);
    }

    @Test
    @DisplayName("没有学习权：拒绝且不落库，文案不得写「请先购买」")
    void rejectWithoutStudyRight() {
        when(enrollmentService.canStudy(eq(STUDENT_ID), any())).thenReturn(false);
        ReviewDTO dto = new ReviewDTO();
        dto.setScore(5);

        assertThatThrownBy(() -> service.submit(STUDENT_ID, COURSE_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请先获得该课程的学习权再评价");
        verify(reviewMapper, never()).insert(any(CourseReview.class));
    }

    @Test
    @DisplayName("企业 / 管理员不能评价（403）")
    void rejectNonLearner() {
        User enterprise = new User();
        enterprise.setId(STUDENT_ID);
        enterprise.setRole(3);
        when(userMapper.selectById(STUDENT_ID)).thenReturn(enterprise);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(5);
        assertThatThrownBy(() -> service.submit(STUDENT_ID, COURSE_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessage("仅学员和讲师可提交课程评价");
        verify(reviewMapper, never()).insert(any(CourseReview.class));
    }

    @Test
    @DisplayName("讲师可以评价别人的课程（完整学生能力）")
    void teacherCanReviewOtherCourse() {
        User teacher = new User();
        teacher.setId(STUDENT_ID);
        teacher.setRole(1);
        when(userMapper.selectById(STUDENT_ID)).thenReturn(teacher);
        when(reviewMapper.selectOne(any(Wrapper.class))).thenReturn(null);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(5);
        dto.setContent("同行视角也有收获");
        service.submit(STUDENT_ID, COURSE_ID, dto);

        verify(reviewMapper).insert(any(CourseReview.class));
        verify(reviewMapper).refreshCourseAggregate(COURSE_ID);
    }

    @Test
    @DisplayName("讲师不能评价自己发布的课程")
    void rejectTeacherOwnCourse() {
        Course own = new Course();
        own.setId(COURSE_ID);
        own.setIsFree(0);
        own.setTeacherId(STUDENT_ID);
        when(courseMapper.selectById(COURSE_ID)).thenReturn(own);

        User teacher = new User();
        teacher.setId(STUDENT_ID);
        teacher.setRole(1);
        when(userMapper.selectById(STUDENT_ID)).thenReturn(teacher);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(5);
        assertThatThrownBy(() -> service.submit(STUDENT_ID, COURSE_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessage("不能评价自己发布的课程");
        verify(reviewMapper, never()).insert(any(CourseReview.class));
    }

    @Test
    @DisplayName("免费课学员有学习权即可评价（enrolled=false 不影响）")
    void freeCourseStudentCanReview() {
        Course free = new Course();
        free.setId(COURSE_ID);
        free.setIsFree(1);
        when(courseMapper.selectById(COURSE_ID)).thenReturn(free);
        when(reviewMapper.selectOne(any(Wrapper.class))).thenReturn(null);

        ReviewDTO dto = new ReviewDTO();
        dto.setScore(4);
        service.submit(STUDENT_ID, COURSE_ID, dto);

        verify(reviewMapper).insert(any(CourseReview.class));
        verify(reviewMapper).refreshCourseAggregate(COURSE_ID);
    }
}
