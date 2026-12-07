package seb.interview.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 报告读取（{@code GET /api/interview/{id}/report}）的双形态。
 *
 * <ul>
 *   <li>新报告：{@code {"legacy":false,"report":{...}}}，{@code report} 是
 *       {@code report_json} 原样解析出来的树（不是 POJO 再序列化，避免字段被二次加工）；</li>
 *   <li>旧记录：{@code {"legacy":true,"score":80.0,"rawResult":"...","createTime":"..."}}，
 *       {@code rawResult} 是 {@code result} 列的原文，<b>不做 JSON 解析、不按 || 拆分</b>。</li>
 * </ul>
 *
 * <p>{@code @JsonInclude(NON_NULL)} 让两种形态互不污染：新报告不会出现 {@code rawResult:null}，
 * 旧记录也不会出现 {@code report:null}。
 */
@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class InterviewReportVO {

    /** 是否旧版记录 */
    private boolean legacy;
    /** 新报告：report_json 的解析结果 */
    private Object report;
    /** 旧记录：旧口径总分 */
    private BigDecimal score;
    /** 旧记录：result 列原文 */
    private String rawResult;
    /** 旧记录：创建时间 */
    private LocalDateTime createTime;
}
