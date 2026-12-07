package seb.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 管理员授予学习权（契约 N21）。 */
@Data
public class GrantEnrollDTO {

    @NotNull(message = "用户ID不能为空")
    private Long userId;

    @NotNull(message = "课程ID不能为空")
    private Long courseId;

    @Size(max = 200, message = "授予说明不能超过 200 字")
    private String reason;
}
