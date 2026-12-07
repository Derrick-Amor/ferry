package seb.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.BusinessException;
import seb.entity.Course;
import seb.entity.UserCourse;
import seb.mapper.CourseMapper;
import seb.mapper.UserCourseMapper;
import seb.service.impl.EnrollmentServiceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EnrollmentService} B2 口径（{@code user_course} 唯一真相源）的单测。
 *
 * <p>B1 版测的是「已支付订单明细」（两步查询），B2 把真相源切到 {@code user_course}
 * 之后测试必须同步换轨——否则「测试全绿、线上判定是另一套口径」。
 * 重点钉死三件事：
 * <ol>
 *   <li>{@code isEnrolled} 认的是 {@code user_course.deleted=0} 的行，不是订单；</li>
 *   <li>{@code grantEnroll} 是单语句 UPSERT：Service 层绝不能出现 selectOne/insert 两步
 *       （并发支付同课会双 INSERT 撞唯一键，导致钱扣了却购买失败）；</li>
 *   <li>已有有效学习权时重复 grant 返回 false，且来源不被改写
 *       （{@code source=order} 不能被一次免费开通洗成 {@code free}，A-S2-4 靠这个）。</li>
 * </ol>
 */
class EnrollmentServiceImplTest {

    private static final Long USER_ID = 5L;
    private static final Long COURSE_ID = 2L;
    private static final Long FREE_COURSE_ID = 1L;
    private static final Long ORDER_ID = 100L;

    private UserCourseMapper userCourseMapper;
    private CourseMapper courseMapper;
    private EnrollmentServiceImpl service;

    @BeforeEach
    void setUp() {
        userCourseMapper = mock(UserCourseMapper.class);
        courseMapper = mock(CourseMapper.class);
        service = new EnrollmentServiceImpl();
        // 字段是 @Resource 注入，单测里没有容器，用反射塞进去
        ReflectionTestUtils.setField(service, "userCourseMapper", userCourseMapper);
        ReflectionTestUtils.setField(service, "courseMapper", courseMapper);
    }

    private static Course course(Long id, int isFree) {
        Course c = new Course();
        c.setId(id);
        c.setIsFree(isFree);
        return c;
    }

    // ------------------------------------------------------------------
    // isEnrolled / canStudy
    // ------------------------------------------------------------------

    @Test
    @DisplayName("user_course 有 deleted=0 的行 -> 已购")
    void enrolledWhenActiveGrantExists() {
        when(userCourseMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        assertThat(service.isEnrolled(USER_ID, COURSE_ID)).isTrue();
    }

    @Test
    @DisplayName("user_course 无有效行（含只有软删行）-> 未购")
    void notEnrolledWhenNoActiveGrant() {
        when(userCourseMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        assertThat(service.isEnrolled(USER_ID, COURSE_ID)).isFalse();
    }

    @Test
    @DisplayName("userId / courseId 为 null -> 未购，且不查库")
    void notEnrolledWhenAnonymous() {
        assertThat(service.isEnrolled(null, COURSE_ID)).isFalse();
        assertThat(service.isEnrolled(USER_ID, null)).isFalse();
        verify(userCourseMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("免费课任何人不查库就能学")
    void canStudyFreeCourseWithoutTouchingDatabase() {
        Course free = course(FREE_COURSE_ID, 1);
        assertThat(service.canStudy(USER_ID, free)).isTrue();
        assertThat(service.canStudy(null, free)).isTrue();
        // 免费课的可学性不由学习权决定，首访前压根没有 user_course 行
        verify(userCourseMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("付费课：买过才能学")
    void canStudyPaidCourseFollowsEnrollment() {
        Course paid = course(COURSE_ID, 0);
        when(userCourseMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        assertThat(service.canStudy(USER_ID, paid)).isTrue();

        when(userCourseMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        assertThat(service.canStudy(USER_ID, paid)).isFalse();
    }

    @Test
    @DisplayName("讲师自己的付费课无需购买即可学习，且不查学习权")
    void canStudyOwnPaidCourseWithoutPurchase() {
        Course paid = course(COURSE_ID, 0);
        paid.setTeacherId(USER_ID);

        assertThat(service.canStudy(USER_ID, paid)).isTrue();
        // 作者不是报名学员：不能因为「能学」就写一行 user_course，报名数会虚增
        verify(userCourseMapper, never()).selectCount(any());
        // 匿名用户不享受作者身份
        assertThat(service.canStudy(null, paid)).isFalse();
    }

    @Test
    @DisplayName("其他讲师的付费课仍需要购买")
    void cannotStudyOtherTeacherPaidCourse() {
        Course paid = course(COURSE_ID, 0);
        paid.setTeacherId(999L);
        when(userCourseMapper.selectCount(any(Wrapper.class))).thenReturn(0L);

        assertThat(service.canStudy(USER_ID, paid)).isFalse();
    }

    @Test
    @DisplayName("course 为 null -> 不可学（不抛 NPE）")
    void canStudyNullCourse() {
        assertThat(service.canStudy(USER_ID, null)).isFalse();
    }

    // ------------------------------------------------------------------
    // grantEnroll：单语句 UPSERT + 返回语义
    // ------------------------------------------------------------------

    @Test
    @DisplayName("无行（affected=1）-> granted=true，Service 不做先查后插")
    void grantNewRowReturnsTrue() {
        when(userCourseMapper.grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null)).thenReturn(1);

        assertThat(service.grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null)).isTrue();

        // 关键：只允许一次 mapper 调用；出现 selectOne / insert 就是「两步写法」回来了
        verify(userCourseMapper, times(1))
                .grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null);
        verify(userCourseMapper, never()).selectOne(any());
        verify(userCourseMapper, never()).insert(any(UserCourse.class));
        verify(userCourseMapper, never()).updateById(any(UserCourse.class));
    }

    @Test
    @DisplayName("退课后重新支付（affected=2 复活）-> granted=true 且来源改写为 order")
    void grantRevivesDeletedRowAndReturnsTrue() {
        when(userCourseMapper.grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null)).thenReturn(2);

        assertThat(service.grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null)).isTrue();
        verify(userCourseMapper).grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null);
    }

    @Test
    @DisplayName("已有有效学习权（isEnrolled=true）-> granted=false，来源原样保留且不写库")
    void grantExistingActiveRowIsNoop() {
        // A-S2-4：已购用户 source=order，再被一次免费开通触达，来源必须还是 order。
        // 真库实测 affectedRows 对「命中但没变」的行返回 1（CLIENT_FOUND_ROWS），
        // 所以幂等判定放在 isEnrolled 上，命中后连 UPSERT 都不发。
        when(userCourseMapper.selectCount(any())).thenReturn(1L);

        assertThat(service.grantEnroll(USER_ID, COURSE_ID, "free", null, null)).isFalse();
        verify(userCourseMapper, never()).grantEnroll(any(), any(), any(), any(), any());
        verify(userCourseMapper, never()).updateById(any(UserCourse.class));
    }

    @Test
    @DisplayName("来源互斥：order 只带 orderId、grant 只带 reason、free 两者都清")
    void grantNormalizesSourceSpecificFields() {
        when(userCourseMapper.grantEnroll(eq(USER_ID), eq(COURSE_ID), any(), any(), any())).thenReturn(1);

        service.grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, "不该带 reason");
        verify(userCourseMapper).grantEnroll(USER_ID, COURSE_ID, "order", ORDER_ID, null);

        service.grantEnroll(USER_ID, COURSE_ID, "grant", ORDER_ID, "管理员补偿");
        verify(userCourseMapper).grantEnroll(USER_ID, COURSE_ID, "grant", null, "管理员补偿");

        service.grantEnroll(USER_ID, COURSE_ID, "free", ORDER_ID, "不该带 reason");
        verify(userCourseMapper).grantEnroll(USER_ID, COURSE_ID, "free", null, null);
    }

    @Test
    @DisplayName("非法来源直接拒绝，不写库")
    void grantRejectsUnknownSource() {
        assertThatThrownBy(() -> service.grantEnroll(USER_ID, COURSE_ID, "hack", null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("无效的学习权来源");
        verify(userCourseMapper, never()).grantEnroll(any(), any(), any(), any(), any());
    }

    // ------------------------------------------------------------------
    // recompute*：委托 CourseMapper，返回值即 affectedRows
    // ------------------------------------------------------------------

    @Test
    @DisplayName("单课重算 -> 调 CourseMapper.recountEnrollCount 并返回受影响行数")
    void recomputeOneDelegatesToMapper() {
        when(courseMapper.recountEnrollCount(COURSE_ID)).thenReturn(1);
        assertThat(service.recomputeEnrollCount(COURSE_ID)).isEqualTo(1);
        verify(courseMapper, times(1)).recountEnrollCount(COURSE_ID);
    }

    @Test
    @DisplayName("全库重算 -> 调 CourseMapper.recountAllEnrollCount 并返回课程数")
    void recomputeAllDelegatesToMapper() {
        when(courseMapper.recountAllEnrollCount()).thenReturn(6);
        assertThat(service.recomputeAllEnrollCount()).isEqualTo(6);
        verify(courseMapper, times(1)).recountAllEnrollCount();
    }

    @Test
    @DisplayName("courseId 为 null 时不碰库，返回 0")
    void recomputeNullCourseIsNoop() {
        assertThat(service.recomputeEnrollCount(null)).isZero();
        verify(courseMapper, never()).recountEnrollCount(any());
    }
}
