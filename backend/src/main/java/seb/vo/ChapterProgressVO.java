package seb.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 一次逐章上报 / 手动完成后的结果。
 *
 * <p>返回的是「重算后的课程进度」而不是前端传上来的百分比：
 * 进度必须由服务端按「已完成章节数 / 章节总数」算出，否则前端传 100 就成了。
 *
 * <p>对应契约：{@code N07} 的 {@code {progress:33.33,completed:true}} 与
 * {@code N08} 的 {@code {progress:66.67}}。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ChapterProgressVO {

    /** 重算后的课程进度（0~100，两位小数） */
    private BigDecimal progress;

    /** 本次涉及的章节是否已完成（有视频的上报到 90% 才为 true） */
    private Boolean completed;
}
