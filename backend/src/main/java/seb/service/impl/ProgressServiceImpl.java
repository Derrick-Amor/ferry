package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.common.BusinessException;
import seb.entity.Course;
import seb.entity.CourseChapter;
import seb.entity.StudyChapterProgress;
import seb.entity.StudyRecord;
import seb.mapper.CourseChapterMapper;
import seb.mapper.CourseMapper;
import seb.mapper.StudyChapterProgressMapper;
import seb.mapper.StudyRecordMapper;
import seb.service.EnrollmentService;
import seb.service.ProgressService;
import seb.vo.ChapterVO;

import jakarta.annotation.Resource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@link ProgressService} 的实现。
 *
 * <p>三条不变量，改动前请先读：
 * <ol>
 *   <li><b>位置单调不减</b>：{@code max_position} 只能变大（SQL 层用 {@code GREATEST}）。
 *       学员拖回前面重看时，「是否完成」不能跟着回退——那是「历史最大」而不是「当前位置」。</li>
 *   <li><b>完成单向</b>：{@code completed} 只允许 0→1，{@code completed_time} 只写一次。</li>
 *   <li><b>进度是算出来的，不是传上来的</b>：{@code completed 章节数 / 章节总数}，
 *       上限 100。前端传的百分比一律不信。</li>
 * </ol>
 */
@Service
public class ProgressServiceImpl implements ProgressService {

    private static final Logger log = LoggerFactory.getLogger(ProgressServiceImpl.class);

    /** 完成阈值：历史最大播放位置达到时长的 90%（PRD §5.2，唯一口径） */
    private static final BigDecimal COMPLETE_RATIO = new BigDecimal("0.9");

    /** 时长合法区间（秒）：1 秒 ~ 24 小时。前端传 0 会让 90% 阈值退化成「开始就算完成」 */
    private static final int MIN_DURATION_SEC = 1;
    private static final int MAX_DURATION_SEC = 86400;

    @Resource private StudyChapterProgressMapper scpMapper;
    @Resource private StudyRecordMapper studyRecordMapper;
    @Resource private CourseChapterMapper courseChapterMapper;
    @Resource private CourseMapper courseMapper;
    @Resource private EnrollmentService enrollmentService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BigDecimal reportChapterPosition(Long userId, Long courseId, Long chapterId,
                                            Integer positionSec, Integer durationSec) {
        if (userId == null) throw new BusinessException("未登录");
        if (courseId == null || chapterId == null) throw new BusinessException("参数错误");
        requireStudyRight(userId, courseId);
        requireChapterOfCourse(courseId, chapterId);

        if (durationSec == null || durationSec < MIN_DURATION_SEC || durationSec > MAX_DURATION_SEC) {
            // 不合法时长不写库：写进去会把「90% 阈值」算错（例如 duration=0 时任何人一上报就算完成）
            throw new BusinessException("章节时长必须在 1 秒到 24 小时之间");
        }
        if (positionSec == null || positionSec < 0) {
            throw new BusinessException("播放位置不合法");
        }
        // 上报位置超过时长按「播到片尾」处理，不报错：播放器在 seek 边界上常会上报 1~2 秒的溢出，
        // 因此这里做收敛而不是拒绝，否则正常播放也会随机 400。
        int position = Math.min(positionSec, durationSec);

        // ① 位置单调不减（GREATEST）+ 章节时长跟随最新上报
        scpMapper.upsertMaxPosition(userId, courseId, chapterId, position, durationSec);

        // ② 到 90% 自动完成。markCompleted 自带 AND completed = 0，
        //    所以「再上报一次 95%」不会重复计数，也不会刷新完成时间。
        //    无视频章节这里通常不达标（position 恒 0），完成只由手动标记驱动。
        if (reachesCompleteThreshold(position, durationSec)) {
            scpMapper.markCompleted(userId, chapterId);
        }

        return recomputeCourseProgress(userId, courseId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BigDecimal markChapterCompleted(Long userId, Long courseId, Long chapterId) {
        if (userId == null) throw new BusinessException("未登录");
        requireStudyRight(userId, courseId);
        CourseChapter chapter = requireChapterOfCourse(courseId, chapterId);
        if (isVideoChapter(chapter)) {
            // 有视频的章节必须真的看到 90%，否则「点一下就完成」会污染进度与证书
            throw new BusinessException("该章节有视频，需播放到 90% 自动完成");
        }
        // 先确保有一行（手动完成可能发生在任何上报之前），再把 completed 置 1。
        // 旧章节的 duration 可能为 null，兜成 1 秒，避免 Math.max 拆箱 NPE
        int chapterDuration = chapter.getDuration() == null ? 1 : Math.max(chapter.getDuration(), 1);
        scpMapper.upsertMaxPosition(userId, courseId, chapterId, 0, chapterDuration);
        scpMapper.markCompleted(userId, chapterId);
        return recomputeCourseProgress(userId, courseId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BigDecimal recomputeCourseProgress(Long userId, Long courseId) {
        if (userId == null || courseId == null) return BigDecimal.ZERO;

        Long total = courseChapterMapper.selectCount(
                new LambdaQueryWrapper<CourseChapter>().eq(CourseChapter::getCourseId, courseId));
        int totalChapters = total == null ? 0 : total.intValue();
        // 分母为 0（课程还没章节）：进度写 0，绝不除零。
        // 也不能写成「100」——没章节的课谈不上学完。
        BigDecimal progress = BigDecimal.ZERO;
        if (totalChapters > 0) {
            int completed = scpMapper.countCompleted(userId, courseId);
            progress = BigDecimal.valueOf(completed)
                    .multiply(BigDecimal.valueOf(100))
                    .divide(BigDecimal.valueOf(totalChapters), 2, RoundingMode.HALF_UP);
            // 理论上不会超 100（分子按 course_id 数、分母也按 course_id 数），
            // 但章节被删/挪课后分子可能残留，兜一道上限，别让前端看到 133.33
            if (progress.compareTo(BigDecimal.valueOf(100)) > 0) {
                progress = BigDecimal.valueOf(100).setScale(2, RoundingMode.HALF_UP);
            }
        }

        StudyRecord record = studyRecordMapper.selectOne(
                new LambdaQueryWrapper<StudyRecord>()
                        .eq(StudyRecord::getUserId, userId)
                        .eq(StudyRecord::getCourseId, courseId));
        LocalDateTime now = LocalDateTime.now();
        if (record == null) {
            record = new StudyRecord();
            record.setUserId(userId);
            record.setCourseId(courseId);
            record.setProgress(progress);
            record.setLastTime(now);
            if (isFinished(progress)) record.setFinishTime(now);
            studyRecordMapper.insert(record);
        } else {
            record.setProgress(progress);
            record.setLastTime(now);
            // 学完时间只写一次：progress 后来又掉回 66.67（讲师加章节）也不能清掉这个事实
            if (isFinished(progress) && record.getFinishTime() == null) {
                record.setFinishTime(now);
            }
            studyRecordMapper.updateById(record);
        }
        return progress;
    }

    @Override
    public boolean isChapterCompleted(Long userId, Long courseId, Long chapterId) {
        if (userId == null || chapterId == null) return false;
        Long c = scpMapper.selectCount(new LambdaQueryWrapper<StudyChapterProgress>()
                .eq(StudyChapterProgress::getUserId, userId)
                .eq(StudyChapterProgress::getCourseId, courseId)
                .eq(StudyChapterProgress::getChapterId, chapterId)
                .eq(StudyChapterProgress::getCompleted, 1));
        return c != null && c > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onChaptersChanged(Long courseId) {
        if (courseId == null) return;
        List<Long> userIds = scpMapper.selectUserIdsByCourse(courseId);
        if (userIds == null || userIds.isEmpty()) return;
        for (Long uid : userIds) {
            try {
                recomputeCourseProgress(uid, courseId);
            } catch (RuntimeException e) {
                // 一个学员算失败不该让整批回滚——章节保存的主流程不应被进度重算拖死
                log.warn("重算学员进度失败，跳过：courseId={}, userId={}", courseId, uid, e);
            }
        }
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 没学习权就不能上报进度（免费课首访会自动开通，所以这里对免费课恒通过）。 */
    private void requireStudyRight(Long userId, Long courseId) {
        Course course = courseMapper.selectById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        if (!enrollmentService.canStudy(userId, course)) throw new BusinessException("请先购买该课程");
    }

    private boolean isFinished(BigDecimal progress) {
        return progress != null && progress.compareTo(BigDecimal.valueOf(100)) >= 0;
    }

    private boolean reachesCompleteThreshold(int position, int duration) {
        if (duration <= 0) return false;
        return BigDecimal.valueOf(position)
                .divide(BigDecimal.valueOf(duration), 6, RoundingMode.HALF_UP)
                .compareTo(COMPLETE_RATIO) >= 0;
    }

    /**
     * 是否视频章节（V7 起按 content_type 判定；老数据回落到「有 videoUrl 即视频」）。
     *
     * <p>视频章节必须真的看到 90%：允许手动完成会让「点一下就学完」，进度和证书都失真。
     * 图文/图片/附件由学员在内容末尾手动标记完成。
     */
    private boolean isVideoChapter(CourseChapter chapter) {
        return ChapterVO.resolveType(chapter) == 1;
    }

    /** 章节必须存在且属于该课程，否则「拿到别的课的 chapterId 上报」会把进度写串。 */
    private CourseChapter requireChapterOfCourse(Long courseId, Long chapterId) {
        CourseChapter chapter = courseChapterMapper.selectById(chapterId);
        if (chapter == null) throw new BusinessException("章节不存在");
        if (!courseId.equals(chapter.getCourseId())) throw new BusinessException("章节不属于该课程");
        return chapter;
    }
}
