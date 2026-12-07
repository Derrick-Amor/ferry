package seb.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 我的投递视图。
 *
 * <p>同样用 NON_NULL：岗位被下架删除后，原实现不会输出 jobId/jobName 这些键。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class JobApplicationVO {

    private Long applyId;

    private Integer applyStatus;

    private LocalDateTime applyTime;

    private Long jobId;

    private String jobName;

    private String companyName;

    private String jobCategory;

    private BigDecimal salaryMin;

    private BigDecimal salaryMax;

    private String city;

    /**
     * 职位当前状态：0.待审核 1.已上架 2.已下架 3.已驳回。
     *
     * <p>职位记录本身还在时才有值；被硬删/脏数据时为 null（NON_NULL 会让该键不出现）。
     */
    private Integer jobStatus;

    /**
     * 职位是否已不存在（被删除）。
     *
     * <p>B1 阶段职位表还没有软删列（V5 才加），所以这里只表达「查不到这条职位」，
     * 与「查得到但状态不是 1」是两回事，前端两个都要看，故分成两个字段。
     */
    private Boolean jobDeleted;

    /**
     * 岗位是否已关闭 = 职位不存在 或 状态≠1。
     *
     * <p>给前端一个布尔量，省得它在模板里写
     * {@code jobStatus !== 1 || jobDeleted} 这种「两处都不许忘」的判断。
     */
    private Boolean closed;
}
