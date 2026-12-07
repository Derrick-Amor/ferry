package seb.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.BusinessException;
import seb.common.cache.ListCache;
import seb.dto.CourseApplyDTO;
import seb.entity.Apply;
import seb.entity.Course;
import seb.entity.CourseChapter;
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
import seb.service.impl.CourseServiceImpl;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 课程修改审核（V8）与软删课程边界。
 *
 * <p>重点不是「能不能保存」，而是四条业务约束：
 * <ol>
 *   <li>只有课程作者能提交修改；</li>
 *   <li>只有已上架且未软删的课程能提交修改；</li>
 *   <li>审核通过时按顺序保留 chapter.id，尾部多余章节删除并清理进度；</li>
 *   <li>软删课程不能再进入学习页（与前端「课程已停开」口径一致）。</li>
 * </ol>
 */
class CourseServiceImplTest {

    private static final Long TEACHER_ID = 2L;
    private static final Long COURSE_ID = 57L;

    private CourseMapper courseMapper;
    private CourseChapterMapper courseChapterMapper;
    private ApplyMapper applyMapper;
    private StudyChapterProgressMapper scpMapper;
    private TagService tagService;
    private ProgressService progressService;
    private ListCache listCache;
    private CourseServiceImpl service;

    /**
     * LambdaUpdateWrapper 需要实体的 TableInfo 缓存；纯单测没有 MyBatis 启动流程，
     * 必须手动初始化，否则会抛 `can not find lambda cache for this entity`。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Course.class);
        TableInfoHelper.initTableInfo(assistant, CourseChapter.class);
    }

    @BeforeEach
    void setUp() {
        courseMapper = mock(CourseMapper.class);
        courseChapterMapper = mock(CourseChapterMapper.class);
        applyMapper = mock(ApplyMapper.class);
        scpMapper = mock(StudyChapterProgressMapper.class);
        tagService = mock(TagService.class);
        progressService = mock(ProgressService.class);
        listCache = mock(ListCache.class);

        service = new CourseServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", courseMapper);
        ReflectionTestUtils.setField(service, "courseChapterMapper", courseChapterMapper);
        ReflectionTestUtils.setField(service, "applyMapper", applyMapper);
        ReflectionTestUtils.setField(service, "scpMapper", scpMapper);
        ReflectionTestUtils.setField(service, "tagService", tagService);
        ReflectionTestUtils.setField(service, "progressService", progressService);
        ReflectionTestUtils.setField(service, "listCache", listCache);
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
        // V8 只用 getById/update；其余依赖不在本测试路径上，但 ServiceImpl 的字段必须非空
        ReflectionTestUtils.setField(service, "courseCollectMapper", mock(CourseCollectMapper.class));
        ReflectionTestUtils.setField(service, "studyRecordMapper", mock(StudyRecordMapper.class));
        ReflectionTestUtils.setField(service, "userMapper", mock(UserMapper.class));
        ReflectionTestUtils.setField(service, "ordersMapper", mock(OrdersMapper.class));
        ReflectionTestUtils.setField(service, "orderItemMapper", mock(OrderItemMapper.class));
        ReflectionTestUtils.setField(service, "userCourseMapper", mock(UserCourseMapper.class));
        ReflectionTestUtils.setField(service, "enrollmentService", mock(EnrollmentService.class));
    }

    @Test
    @DisplayName("非作者提交修改 → 403，且不写申请")
    void submitUpdateRejectsNonOwner() {
        when(courseMapper.selectOne(any())).thenReturn(course(TEACHER_ID, 1, 0));

        assertThatThrownBy(() -> service.submitUpdate(999L, COURSE_ID, dto()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("无权修改该课程");
        verify(applyMapper, never()).insert(any(Apply.class));
    }

    @Test
    @DisplayName("下架课程提交修改 → 400，且不写申请")
    void submitUpdateRejectsOfflineCourse() {
        when(courseMapper.selectOne(any())).thenReturn(course(TEACHER_ID, 2, 0));

        assertThatThrownBy(() -> service.submitUpdate(TEACHER_ID, COURSE_ID, dto()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("只有已上架的课程可以提交修改");
        verify(applyMapper, never()).insert(any(Apply.class));
    }

    @Test
    @DisplayName("合法提交 → apply_type=5 待审申请 + pending 快照")
    void submitUpdateCreatesPendingApply() {
        Course course = course(TEACHER_ID, 1, 0);
        when(courseMapper.selectOne(any())).thenReturn(course);
        when(courseMapper.update(isNull(), any())).thenReturn(1);
        doAnswer(inv -> {
            Apply a = inv.getArgument(0);
            a.setId(9001L);
            return 1;
        }).when(applyMapper).insert(any(Apply.class));

        Long applyId = service.submitUpdate(TEACHER_ID, COURSE_ID, dto());

        assertThat(applyId).isEqualTo(9001L);
        ArgumentCaptor<Apply> captor = ArgumentCaptor.forClass(Apply.class);
        verify(applyMapper).insert(captor.capture());
        Apply saved = captor.getValue();
        assertThat(saved.getApplyType()).isEqualTo(5);
        assertThat(saved.getTargetId()).isEqualTo(COURSE_ID);
        assertThat(saved.getApplicantId()).isEqualTo(TEACHER_ID);
        assertThat(saved.getStatus()).isZero();
        verify(courseMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("已有待审修改 → 复用原申请，不新增 apply 行")
    void submitUpdateReusesPendingApply() {
        Course course = course(TEACHER_ID, 1, 0);
        course.setPendingApplyId(9001L);
        when(courseMapper.selectOne(any())).thenReturn(course);
        Apply existing = new Apply();
        existing.setId(9001L);
        existing.setStatus(0);
        when(applyMapper.selectById(9001L)).thenReturn(existing);
        when(courseMapper.update(isNull(), any())).thenReturn(1);

        Long applyId = service.submitUpdate(TEACHER_ID, COURSE_ID, dto());

        assertThat(applyId).isEqualTo(9001L);
        verify(applyMapper, never()).insert(any(Apply.class));
        verify(applyMapper).updateById(existing);
        verify(courseMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("旧待审申请已处理 → 新建一条，不复用已处理记录")
    void submitUpdateCreatesNewApplyWhenPendingProcessed() {
        Course course = course(TEACHER_ID, 1, 0);
        course.setPendingApplyId(9001L);
        when(courseMapper.selectOne(any())).thenReturn(course);
        Apply processed = new Apply();
        processed.setId(9001L);
        processed.setStatus(1);
        when(applyMapper.selectById(9001L)).thenReturn(processed);
        when(courseMapper.update(isNull(), any())).thenReturn(1);
        doAnswer(inv -> {
            Apply a = inv.getArgument(0);
            a.setId(9002L);
            return 1;
        }).when(applyMapper).insert(any(Apply.class));

        Long applyId = service.submitUpdate(TEACHER_ID, COURSE_ID, dto());

        assertThat(applyId).isEqualTo(9002L);
        verify(applyMapper).insert(any(Apply.class));
        verify(applyMapper, never()).updateById(any(Apply.class));
        verify(courseMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("并发提交撞 V9 唯一索引 → 400 可读提示，不写 pending")
    void submitUpdateTranslatesDuplicatePendingKey() {
        when(courseMapper.selectOne(any())).thenReturn(course(TEACHER_ID, 1, 0));
        when(applyMapper.insert(any(Apply.class)))
                .thenThrow(new DuplicateKeyException("uk_apply_pending_course_change"));

        assertThatThrownBy(() -> service.submitUpdate(TEACHER_ID, COURSE_ID, dto()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("该课程已有待审核的修改申请，请刷新后重试");
        verify(courseMapper, never()).update(isNull(), any());
    }

    @Test
    @DisplayName("审核通过：写回课程/标签/章节，保留旧 chapter.id，删除多余章节并重算进度")
    void applyPendingChangeWritesBackAndKeepsChapterIds() throws Exception {
        CourseApplyDTO dto = dto();
        dto.setCourseName("改名后的课程");
        dto.setIsFree(1);
        dto.setTechSystems(List.of("Java"));
        dto.setTechDirections(List.of("后端"));

        when(courseMapper.selectById(COURSE_ID)).thenReturn(course(TEACHER_ID, 1, 0));
        when(courseMapper.selectPendingPayload(COURSE_ID))
                .thenReturn(new ObjectMapper().writeValueAsString(dto));
        when(courseMapper.update(isNull(), any())).thenReturn(1);

        CourseChapter old1 = chapter(101L, 1);
        CourseChapter old2 = chapter(102L, 2);
        when(courseChapterMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(old1, old2)));

        service.applyPendingChange(COURSE_ID);

        // 第 1 章原地更新（保留 id=101），第 2 章被删除并清理其进度行
        verify(courseChapterMapper).update(isNull(), any());
        verify(courseChapterMapper).deleteById(102L);
        verify(scpMapper).delete(any());
        verify(tagService).replaceTags(COURSE_ID, List.of("Java"), List.of("后端"));
        verify(progressService).onChaptersChanged(COURSE_ID);
        verify(listCache).invalidate("course");
        verify(courseMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("空快照 → 只清 pending，不碰课程与章节")
    void applyPendingChangeWithBlankPayloadOnlyClearsPending() {
        when(courseMapper.selectById(COURSE_ID)).thenReturn(course(TEACHER_ID, 1, 0));
        when(courseMapper.selectPendingPayload(COURSE_ID)).thenReturn("  ");
        when(courseMapper.update(isNull(), any())).thenReturn(1);

        service.applyPendingChange(COURSE_ID);

        verify(courseChapterMapper, never()).selectList(any());
        verify(courseChapterMapper, never()).deleteById(anyLong());
        verify(progressService, never()).onChaptersChanged(anyLong());
        verify(courseMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("软删课程进入学习页 → 400「课程已停开」")
    void studyRejectsDeletedCourse() {
        when(courseMapper.selectById(COURSE_ID)).thenReturn(course(TEACHER_ID, 1, 1));

        assertThatThrownBy(() -> service.study(5L, COURSE_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessage("课程已停开，学习记录已保留");
        verify(courseChapterMapper, never()).selectList(any());
    }

    private Course course(Long teacherId, int status, int deleted) {
        Course c = new Course();
        c.setId(COURSE_ID);
        c.setCourseName("旧课程名");
        c.setTeacherId(teacherId);
        c.setStatus(status);
        c.setDeleted(deleted);
        c.setIsFree(0);
        c.setPrice(BigDecimal.valueOf(199));
        return c;
    }

    private CourseChapter chapter(Long id, int sortNo) {
        CourseChapter ch = new CourseChapter();
        ch.setId(id);
        ch.setCourseId(COURSE_ID);
        ch.setChapterName("旧章节" + sortNo);
        ch.setContentType(1);
        ch.setVideoUrl("/uploads/lesson-video/old.mp4");
        ch.setDuration(60);
        ch.setSortNo(sortNo);
        return ch;
    }

    private CourseApplyDTO dto() {
        CourseApplyDTO dto = new CourseApplyDTO();
        dto.setCourseName("新课程名");
        dto.setCourseType(1);
        dto.setTechSystems(List.of("Java"));
        dto.setIsFree(0);
        dto.setPrice(BigDecimal.valueOf(299));
        dto.setDescription("修改说明");
        CourseApplyDTO.ChapterItem ch = new CourseApplyDTO.ChapterItem();
        ch.setChapterName("第一章");
        ch.setContentType(1);
        ch.setVideoUrl("/uploads/lesson-video/new.mp4");
        ch.setDuration(60);
        dto.setChapters(List.of(ch));
        return dto;
    }
}
