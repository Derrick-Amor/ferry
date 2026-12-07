package seb.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import seb.entity.Course;
import seb.entity.CourseChapter;
import seb.entity.StudyRecord;
import seb.mapper.CourseChapterMapper;
import seb.mapper.CourseMapper;
import seb.mapper.StudyChapterProgressMapper;
import seb.mapper.StudyRecordMapper;
import seb.service.impl.ProgressServiceImpl;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 逐章进度服务（T-B2-26）的单测。
 *
 * <p>核心不是「能不能算百分比」，而是三条不变量：
 * <ol>
 *   <li>完成阈值 90% 边界（89 / 90 / 92）；</li>
 *   <li>播放位置倒退不回退完成态；</li>
 *   <li>分母变化不超 100、finish_time 只写一次。</li>
 * </ol>
 *
 * <p>「位置单调不减」真正的保证在 mapper 的 {@code GREATEST} 与
 * {@code AND completed = 0} 里（SQL 层），本单测验证的是 Service 不会
 * 因为一次低位置上报就重置完成态或改写 finish_time；SQL 层由端到端
 * 「90% → 拖回 10%」那条实测覆盖。
 */
class ProgressServiceImplTest {

    private static final Long USER_ID = 5L;
    private static final Long COURSE_ID = 2L;
    private static final Long CHAPTER_ID = 11L;
    /** 课程共 7 个有效章节：1 个完成就是 14.29% */
    private static final long TOTAL_CHAPTERS = 7L;

    private StudyChapterProgressMapper scpMapper;
    private StudyRecordMapper studyRecordMapper;
    private CourseChapterMapper courseChapterMapper;
    private CourseMapper courseMapper;
    private EnrollmentService enrollmentService;
    private ProgressServiceImpl service;

    @BeforeEach
    void setUp() {
        scpMapper = mock(StudyChapterProgressMapper.class);
        studyRecordMapper = mock(StudyRecordMapper.class);
        courseChapterMapper = mock(CourseChapterMapper.class);
        courseMapper = mock(CourseMapper.class);
        enrollmentService = mock(EnrollmentService.class);
        service = new ProgressServiceImpl();
        ReflectionTestUtils.setField(service, "scpMapper", scpMapper);
        ReflectionTestUtils.setField(service, "studyRecordMapper", studyRecordMapper);
        ReflectionTestUtils.setField(service, "courseChapterMapper", courseChapterMapper);
        ReflectionTestUtils.setField(service, "courseMapper", courseMapper);
        ReflectionTestUtils.setField(service, "enrollmentService", enrollmentService);

        Course course = new Course();
        course.setId(COURSE_ID);
        course.setIsFree(0);
        when(courseMapper.selectById(COURSE_ID)).thenReturn(course);
        when(enrollmentService.canStudy(eq(USER_ID), any())).thenReturn(true);

        CourseChapter chapter = new CourseChapter();
        chapter.setId(CHAPTER_ID);
        chapter.setCourseId(COURSE_ID);
        chapter.setVideoUrl("");           // 无视频章节
        chapter.setDuration(100);
        when(courseChapterMapper.selectById(CHAPTER_ID)).thenReturn(chapter);
        when(courseChapterMapper.selectCount(any(Wrapper.class))).thenReturn(TOTAL_CHAPTERS);

        when(scpMapper.upsertMaxPosition(any(), any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(scpMapper.markCompleted(any(), any())).thenReturn(1);
        when(studyRecordMapper.insert(any(StudyRecord.class))).thenReturn(1);
        when(studyRecordMapper.updateById(any(StudyRecord.class))).thenReturn(1);
    }

    private void completedChapters(int n) {
        when(scpMapper.countCompleted(USER_ID, COURSE_ID)).thenReturn(n);
    }

    private void existingRecord(StudyRecord record) {
        when(studyRecordMapper.selectOne(any(Wrapper.class))).thenReturn(record);
    }

    /** 捕获真正写进 study_record 的那个对象。 */
    private StudyRecord writtenRecord(boolean insert) {
        ArgumentCaptor<StudyRecord> captor = ArgumentCaptor.forClass(StudyRecord.class);
        if (insert) {
            verify(studyRecordMapper).insert(captor.capture());
        } else {
            verify(studyRecordMapper).updateById(captor.capture());
        }
        return captor.getValue();
    }

    @Test
    @DisplayName("89% 不算完成：不调 markCompleted，进度保持 0")
    void below90NotCompleted() {
        completedChapters(0);
        existingRecord(null);

        BigDecimal p = service.reportChapterPosition(USER_ID, COURSE_ID, CHAPTER_ID, 89, 100);

        assertThat(p).isEqualByComparingTo("0.00");
        verify(scpMapper, never()).markCompleted(any(), any());
        assertThat(writtenRecord(true).getFinishTime()).isNull();
    }

    @Test
    @DisplayName("90% 恰好完成：标记完成，进度 = 1/7 = 14.29")
    void exactly90Completed() {
        completedChapters(1);
        existingRecord(null);

        BigDecimal p = service.reportChapterPosition(USER_ID, COURSE_ID, CHAPTER_ID, 90, 100);

        assertThat(p).isEqualByComparingTo("14.29");
        verify(scpMapper, times(1)).markCompleted(USER_ID, CHAPTER_ID);
        assertThat(writtenRecord(true).getProgress()).isEqualByComparingTo("14.29");
    }

    @Test
    @DisplayName("92% 完成：与 90% 同结果，不重复计分")
    void above90Completed() {
        completedChapters(1);
        existingRecord(null);

        BigDecimal p = service.reportChapterPosition(USER_ID, COURSE_ID, CHAPTER_ID, 92, 100);

        assertThat(p).isEqualByComparingTo("14.29");
        verify(scpMapper, times(1)).markCompleted(USER_ID, CHAPTER_ID);
    }

    @Test
    @DisplayName("拖回 10% 不回退完成态：不重置进度、不重复标完成")
    void rewindDoesNotRegress() {
        completedChapters(1);
        existingRecord(null);

        service.reportChapterPosition(USER_ID, COURSE_ID, CHAPTER_ID, 90, 100);
        // 位置倒退：SQL 层 GREATEST 保住 max_position，Service 层不能把已完成状态清掉
        BigDecimal after = service.reportChapterPosition(USER_ID, COURSE_ID, CHAPTER_ID, 10, 100);

        assertThat(after).isEqualByComparingTo("14.29");
        // 第二次上报比例 0.1 < 0.9，不应再触发 markCompleted（AND completed=0 的 Service 侧镜像）
        verify(scpMapper, times(1)).markCompleted(any(), any());
        // 两次上报都真的发了，位置 10 也传给 mapper（由 GREATEST 决定最终值）
        verify(scpMapper, times(2)).upsertMaxPosition(eq(USER_ID), eq(COURSE_ID), eq(CHAPTER_ID), anyInt(), anyInt());
    }

    @Test
    @DisplayName("讲师加章节导致分母变小/分子变大时，进度封顶 100 不溢出")
    void progressCappedAt100() {
        // 章节被删过：已完成 10 章，但当前有效章节只有 7 章 → 142.86 必须截成 100
        when(scpMapper.countCompleted(USER_ID, COURSE_ID)).thenReturn(10);
        existingRecord(null);

        BigDecimal p = service.recomputeCourseProgress(USER_ID, COURSE_ID);

        assertThat(p).isEqualByComparingTo("100.00");
        assertThat(writtenRecord(true).getFinishTime()).isNotNull();
    }

    @Test
    @DisplayName("课程还没章节时进度为 0，绝不除零")
    void zeroChaptersMeansZeroProgress() {
        when(courseChapterMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        existingRecord(null);

        BigDecimal p = service.recomputeCourseProgress(USER_ID, COURSE_ID);

        assertThat(p).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("首次达 100 写 finish_time，二次重算不覆盖")
    void finishTimeWrittenOnlyOnce() {
        when(scpMapper.countCompleted(USER_ID, COURSE_ID)).thenReturn(7);
        existingRecord(null);

        service.recomputeCourseProgress(USER_ID, COURSE_ID);
        LocalDateTime first = writtenRecord(true).getFinishTime();
        assertThat(first).isNotNull();

        // 模拟第二次重算时从库里读到已带 finish_time 的行（讲师加了章节，进度回落到 87.50）
        StudyRecord persisted = new StudyRecord();
        persisted.setId(99L);
        persisted.setUserId(USER_ID);
        persisted.setCourseId(COURSE_ID);
        persisted.setFinishTime(first);
        org.mockito.Mockito.reset(studyRecordMapper);
        existingRecord(persisted);
        when(studyRecordMapper.updateById(any(StudyRecord.class))).thenReturn(1);
        when(courseChapterMapper.selectCount(any(Wrapper.class))).thenReturn(8L);

        BigDecimal p = service.recomputeCourseProgress(USER_ID, COURSE_ID);

        assertThat(p).isEqualByComparingTo("87.50");
        assertThat(writtenRecord(false).getFinishTime()).isEqualTo(first);
    }

    @Test
    @DisplayName("讲师改章节后批量重算所有学员")
    void onChaptersChangedRecomputesEveryLearner() {
        when(scpMapper.selectUserIdsByCourse(COURSE_ID)).thenReturn(List.of(5L, 6L));
        completedChapters(1);
        existingRecord(null);

        service.onChaptersChanged(COURSE_ID);

        // 两个学员各写一次 study_record
        verify(studyRecordMapper, times(2)).insert(any(StudyRecord.class));
    }
}
