package seb.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 逐章播放位置上报（{@code POST /api/course/progress/chapter}，契约 N07）。
 *
 * <p>{@code position} / {@code duration} 都是**秒**（S-3：全站统一秒，别再出现「分钟/秒」混用）。
 * 范围校验写在这里而不是靠库约束：库约束只能回「数据不符合业务约束」这种通用文案，
 * 而 PRD 的断言是逐字比对的（「播放位置不合法」）。
 */
@Data
public class ChapterProgressDTO {

    @NotNull(message = "课程ID不能为空")
    private Long courseId;

    @NotNull(message = "章节ID不能为空")
    private Long chapterId;

    /** 本次播放位置（秒），可为 0（从头开始）；超过时长由 Service 收敛到时长 */
    @NotNull(message = "播放位置不能为空")
    @Min(value = 0, message = "播放位置不合法")
    private Integer position;

    /** 章节总时长（秒）；1~86400（24 小时）。0 会让「90% 阈值」退化成「一播就算完成」 */
    @NotNull(message = "章节时长不能为空")
    @Min(value = 1, message = "章节时长必须在 1 秒到 24 小时之间")
    @Max(value = 86400, message = "章节时长必须在 1 秒到 24 小时之间")
    private Integer duration;
}
