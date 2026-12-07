package seb.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 提交课程评价（契约 N05）。
 *
 * <p>逐字段文案写在这里而不是靠库约束：{@code chk_course_review_score} 只能回
 * 「数据不符合业务约束」这种通用文案，而 PRD 的断言是逐字比对的
 * （A-S1-7 要求含「1~5」、A-S1-4 要求含「500」）。
 */
@Data
public class ReviewDTO {

    @NotNull(message = "评分不能为空")
    @Min(value = 1, message = "评分需在 1~5 之间")
    @Max(value = 5, message = "评分需在 1~5 之间")
    private Integer score;

    @Size(max = 500, message = "评论不能超过 500 字")
    private String content;

    /** 0 实名 / 1 匿名；不传按实名 */
    @Min(value = 0, message = "匿名标记只能是 0 或 1")
    @Max(value = 1, message = "匿名标记只能是 0 或 1")
    private Integer anonymous;
}
