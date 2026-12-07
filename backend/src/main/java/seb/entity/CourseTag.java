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
 * 课程标签（V5）：技术体系 / 技术方向的多值载体。
 *
 * <p>{@code tag_type}：{@code system} 技术体系 / {@code direction} 技术方向。
 * 唯一键 {@code (course_id, tag_type, tag_value)} 保证重复勾选同一标签不会多落一行（A-T1-6）。
 *
 * <p>为什么不继续用 {@code course.tech_system varchar(50)}：14 个体系全选约 60 字符，
 * 单值列装不下，加宽列也表达不了「多选」。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("course_tag")
public class CourseTag {

    public static final String TYPE_SYSTEM = "system";
    public static final String TYPE_DIRECTION = "direction";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long courseId;
    private String tagType;
    private String tagValue;
    /** 展示顺序：按提交顺序 */
    private Integer sortNo;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
