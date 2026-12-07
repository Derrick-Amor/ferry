package seb.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 手动标记章节完成（{@code POST /api/course/chapter/{chapterId}/complete}，契约 N08）。
 *
 * <p>路径里带 {@code chapterId}、body 里带 {@code courseId}：两者组合才能校验
 * 「这一章确实属于这门课，且我对这门课有学习权」。只用 chapterId 的话，
 * 拿到别人的 chapterId 就能往别人的课程进度里写东西。
 */
@Data
public class ChapterCompleteDTO {

    @NotNull(message = "课程ID不能为空")
    private Long courseId;
}
