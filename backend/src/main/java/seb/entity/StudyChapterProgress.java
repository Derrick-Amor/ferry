package seb.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户逐章学习进度（{@code study_chapter_progress}）。
 *
 * <p>完成判定的<b>唯一口径</b>（PRD §5.2）：有视频的章节看
 * {@code maxPosition / duration >= 0.9}；无视频章节（图文 / 实验）由学员手动标记完成。
 *
 * <p>三个字段的语义容易写错，这里钉死：
 * <ul>
 *   <li>{@code maxPosition} —— <b>历史最大</b>播放位置（秒），单调不减。
 *       学员拖回前面重看时写 {@code GREATEST(max_position, 新位置)}，不能用覆盖写，
 *       否则「看完了又拖回去」会让完成度回退。</li>
 *   <li>{@code duration} —— 上报那一刻的章节总时长（秒），用于算 90% 阈值。
 *       跟着一起更新，讲师改了章节时长后老进度不会永远按旧阈值判。</li>
 *   <li>{@code completed} —— <b>单向</b>标记，只能 0→1，且完成时间只写一次。</li>
 * </ul>
 *
 * <p>唯一键 {@code uk_scp_user_chapter (user_id, chapter_id)}：一人一章一行，
 * 逐章上报走 {@code INSERT ... ON DUPLICATE KEY UPDATE} 而不是「先查再决定插还是改」。
 *
 * <p>{@code courseId} 是冗余列（章节已经隐含课程），只用于按课程聚合与重算；
 * V4 刻意没给它加外键——删课靠 {@code fk_scp_chapter} 一条级联路径就够，
 * 再加一条指向 course 的外键会让级联出现两条路径。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("study_chapter_progress")
public class StudyChapterProgress {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 冗余列，便于按课程聚合重算；不加外键，见类注释 */
    private Long courseId;

    private Long chapterId;

    /** 历史最大播放位置（秒），单调不减 */
    private Integer maxPosition;

    /** 上报时的章节总时长（秒） */
    private Integer duration;

    /** 0 未完成 / 1 已完成（单向，不回退） */
    private Integer completed;

    private LocalDateTime completedTime;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
