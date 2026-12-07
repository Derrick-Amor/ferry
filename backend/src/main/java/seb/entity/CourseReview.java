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
 * 课程评价（V5）：一人一课一条，可改不可增。
 *
 * <p>唯一键 {@code (user_id, course_id)} 不含 {@code deleted}：同一个人对同一门课
 * 终身只有一条记录，重复提交走 UPDATE（PRD A-S1-2），数据库层直接挡住「一个账号两条评价」。
 *
 * <p>{@code anonymous=1} 只隐藏昵称，评分照算——匿名的目的是保护表达，不是让评价失效。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("course_review")
public class CourseReview {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long courseId;
    /** 1~5 星 */
    private Integer score;
    /** 文字评论，≤500 字，可为空 */
    private String content;
    /** 0 实名 / 1 匿名 */
    private Integer anonymous;
    /** 0 有效 / 1 已隐藏（本批无删除入口，预留） */
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
