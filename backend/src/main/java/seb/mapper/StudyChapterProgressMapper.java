package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import seb.entity.StudyChapterProgress;

import java.util.List;

/**
 * {@code study_chapter_progress} 的数据访问：逐章播放位置与完成标记。
 *
 * <p>三条语句都刻意写成「一条 SQL 完成一次状态迁移」，不先查再改：
 * <ol>
 *   <li>{@link #upsertMaxPosition} —— 播放器每十几秒上报一次，一人一章在整段视频里
 *       能上报上百次。先查再改是两次往返 + 一次可能的并发覆盖；直接
 *       {@code INSERT ... ON DUPLICATE KEY UPDATE} 是一次原子写，且天然幂等。</li>
 *   <li>{@link #markCompleted} —— 带 {@code AND completed = 0}，保证完成标记单向、
 *       且 {@code completed_time} 只写一次（重复上报不会把完成时间刷成最新）。</li>
 *   <li>{@link #countCompleted} —— 重算课程进度时数已完成章节数。</li>
 * </ol>
 *
 * <p>{@code @MapperScan("seb.mapper")} 已全局扫描，不需要 {@code @Mapper} 注解。
 */
public interface StudyChapterProgressMapper extends BaseMapper<StudyChapterProgress> {

    /**
     * 上报一次播放位置（不存在则插入，存在则取最大值并更新时长）。
     *
     * <p><b>{@code max_position = GREATEST(...)} 是关键，不能写成普通赋值</b>：
     * 学员看完第 90% 后拖回开头重看，如果按上报值直接覆盖，{@code max_position}
     * 会从 90% 掉回 5%，「是否完成」的判定（>= 90%）随之翻转，进度页会出现
     * 「昨天学完了、今天又变成没学完」。{@code GREATEST`} 保证这一列只增不减。
     *
     * <p>{@code duration} 则用 {@code VALUES(duration)} 覆盖：章节时长被讲师改过之后，
     * 90% 阈值应该按新时长算，这一列跟着最新一次上报走才对。
     *
     * <p>依赖唯一键 <b>{@code uk_scp_user_chapter (user_id, chapter_id)}</b>——
     * {@code ON DUPLICATE KEY UPDATE} 只在撞上唯一键/主键时才走 UPDATE 分支。
     * 该唯一键由 V4 的建表语句创建；若哪天有人把它改成普通索引，这条语句会变成
     * 「每次都插入新行」而不会报错（表里堆重复行，{@code COUNT} 类查询悄悄翻倍），
     * 所以这里把它写进注释当成契约。
     *
     * <p>{@code course_id} 只在插入时写：一行进表后归属不会再变，没必要每次上报都覆盖。
     *
     * @param userId   用户ID
     * @param courseId 课程ID（插入时写入，用于按课程聚合）
     * @param chapterId 章节ID
     * @param position 本次上报的播放位置（秒）
     * @param duration 本次上报的章节总时长（秒）
     * @return 影响行数：插入返回 1，更新返回 2（MySQL 语义），值未变可能返回 0
     */
    @Update("INSERT INTO `study_chapter_progress` "
            + "(`user_id`, `course_id`, `chapter_id`, `max_position`, `duration`, `completed`, `create_time`, `update_time`) "
            + "VALUES (#{userId}, #{courseId}, #{chapterId}, #{position}, #{duration}, 0, NOW(), NOW()) "
            + "ON DUPLICATE KEY UPDATE "
            + "`max_position` = GREATEST(`max_position`, VALUES(`max_position`)), "
            + "`duration` = VALUES(`duration`), "
            + "`update_time` = NOW()")
    int upsertMaxPosition(@Param("userId") Long userId,
                          @Param("courseId") Long courseId,
                          @Param("chapterId") Long chapterId,
                          @Param("position") Integer position,
                          @Param("duration") Integer duration);

    /**
     * 标记某章为已完成（单向，只写一次完成时间）。
     *
     * <p>{@code AND completed = 0} 有两个作用：一是完成状态不可回退（0→1 之后
     * 任何重复调用都不再影响任何行）；二是 {@code completed_time} 只在第一次写入，
     * 否则每上报一次就被刷成「刚刚」，报表里「什么时候学完的」会永远等于今天。
     *
     * @param userId    用户ID
     * @param chapterId 章节ID
     * @return 影响行数：1 表示本次由未完成变为完成，0 表示本来就已完成或没有这行
     */
    @Update("UPDATE `study_chapter_progress` SET `completed` = 1, `completed_time` = NOW(), `update_time` = NOW() "
            + "WHERE `user_id` = #{userId} AND `chapter_id` = #{chapterId} AND `completed` = 0")
    int markCompleted(@Param("userId") Long userId, @Param("chapterId") Long chapterId);

    /**
     * 某人在某课程下已完成的章节数（用于重算课程进度）。
     *
     * <p>按 {@code idx_scp_course_user (course_id, user_id, completed)} 走覆盖索引，
     * 不需要回表。
     *
     * @param userId   用户ID
     * @param courseId 课程ID
     * @return 已完成章节数；没有记录时返回 0
     */
    @Select("SELECT COUNT(*) FROM `study_chapter_progress` "
            + "WHERE `user_id` = #{userId} AND `course_id` = #{courseId} AND `completed` = 1")
    int countCompleted(@Param("userId") Long userId, @Param("courseId") Long courseId);

    /**
     * 某课程下所有有逐章进度记录的学员ID（用于讲师增删章节后批量重算）。
     *
     * <p>{@code DISTINCT}：一人多章会返回多行，聚合前必须去重，否则同一个人的进度会被重算 N 次。
     * 走 {@code idx_scp_course_user (course_id, user_id, completed)} 的前两列，
     * 一百人的课也只有一百行结果，不是「扫全表」。
     *
     * @param courseId 课程ID
     * @return 学员ID列表（可能为空）
     */
    @Select("SELECT DISTINCT `user_id` FROM `study_chapter_progress` WHERE `course_id` = #{courseId}")
    List<Long> selectUserIdsByCourse(@Param("courseId") Long courseId);
}
