package seb.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("job")
public class Job {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String jobName;
    private Long companyId;
    private String companyName;
    /**
     * 职位的发布者（user.id）。
     *
     * <p>下架申请必须校验调用者是不是发布者，而 {@code company_id} 指向的
     * company 表没有 user 关联，判不出归属，所以单独记一列。
     * 迁移前的历史数据由 V2 回填，理论上不会为 NULL；为 NULL 时按「无主职位」处理，
     * 任何非管理员的下架申请都会被拒。
     */
    private Long publisherId;
    private String jobCategory;
    private BigDecimal salaryMin;
    private BigDecimal salaryMax;
    private String city;
    private String education;
    private String experience;
    private String description;
    private Integer applyCount;
    private Integer collectCount;
    private LocalDateTime listTime;
    private Integer status;

    /**
     * 软删标记：0 正常 / 1 已删除（不物理删，已投递的学员仍能看到这条投递记录）。
     *
     * <p>V4 起才有这一列，与 {@code course.deleted} 同一套语义与类型（Integer，不用 Boolean，
     * 理由见 {@code Course#deleted} 的注释）。
     */
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
