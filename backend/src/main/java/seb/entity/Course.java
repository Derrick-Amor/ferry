package seb.entity;

import com.baomidou.mybatisplus.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("course")
public class Course {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String courseName;
    private Integer courseType; // 1.理论 2.实训 3.认证
    private String techSystem;
    private String techDirection;
    private String courseLevel;
    private Integer isFree;
    private BigDecimal price;
    private Long teacherId;
    private String teacherName;
    private String coverImage;
    private String description;
    private BigDecimal rating;
    /** 评价条数快照（V5）：由 course_review 聚合写入，与 rating 同一次更新 */
    private Integer reviewCount;
    private Integer enrollCount;
    private LocalDateTime listTime;
    /** 0.待审核 1.已上架 2.已下架 3.驳回 */
    private Integer status;

    /**
     * 软删标记：0 正常 / 1 已删除（不物理删，已购学员仍可见并保留学习记录）。
     *
     * <p>V4 起才有这一列。为什么不用 Boolean：库里是 {@code tinyint}（4 位）而不是
     * {@code tinyint(1)}，MyBatis-Plus 只对后者自动映射 Boolean；用 Integer 与
     * {@code status}/{@code isFree} 的既有写法一致，也避开「非 0/1 值被静默折算」。
     */
    private Integer deleted; //0.待审核 1.已上架 2.已下架 3.驳回

    /** 待审核的课程修改快照（CourseApplyDTO JSON，V8）；审核通过/驳回后清空 */
    @TableField(select = false)
    private String pendingPayload;

    /** 待审核修改对应的 apply.id（V8）；没有待审修改时为 null */
    private Long pendingApplyId;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill =  FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
