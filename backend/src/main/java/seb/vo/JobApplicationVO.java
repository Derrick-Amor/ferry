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
}
