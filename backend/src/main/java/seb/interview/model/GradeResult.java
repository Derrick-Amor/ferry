package seb.interview.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 单题评分产物：逐点判定 + 两个整体维度 + 改进方向。
 *
 * <p>三层数据来源要分清，否则权重会被模型篡改：
 * <ul>
 *   <li>模型只回 {@code code / verdict / evidence / reason}（{@link Verdict} 的前四个字段之外的
 *       {@code point / weight} 由服务端按 code 从 rubric 回填）；</li>
 *   <li>{@code tech} 完全由「权重 × 判定系数」算出，可复算、可审计；</li>
 *   <li>{@code structure / match} 是模型给的整体分（0~100），只做区间夹取，不参与加权。</li>
 * </ul>
 *
 * <p>内层用静态类而不是 record：{@code verifyEvidence} 需要就地改写 verdict
 * （证据不是原文子串时强制降为 miss），record 的不可变会让这段逻辑变成一堆 copy 构造。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GradeResult {

    /** 判定：命中 */
    public static final String HIT = "hit";
    /** 判定：部分命中 */
    public static final String PARTIAL = "partial";
    /** 判定：未命中 */
    public static final String MISS = "miss";

    private List<Verdict> verdicts = new ArrayList<>();
    private Dim structure;
    private Dim match;
    /** 技术准确度 0~100，由权重算出 */
    private BigDecimal tech;
    /** 未命中的考察点原文（服务端由 verdicts 推导，模型可以不给） */
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
    private List<String> missing = new ArrayList<>();
    /** 改进方向 1 条；模型经常写成裸字符串而不是数组，这里两种都收 */
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
    private List<String> advice = new ArrayList<>();

    /**
     * 判定系数：hit=1 / partial=0.5 / miss=0。未知判定一律按 0 算（宁可少给分）。
     *
     * @param verdict 判定
     * @return 系数
     */
    public static BigDecimal coefficient(String verdict) {
        if (HIT.equals(verdict)) {
            return BigDecimal.ONE;
        }
        if (PARTIAL.equals(verdict)) {
            return new BigDecimal("0.5");
        }
        return BigDecimal.ZERO;
    }

    /** 单个考察点的判定。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Verdict {
        private String code;
        /** 服务端按 code 回填，模型给的值会被覆盖 */
        private String point;
        /** 服务端按 code 回填 */
        private BigDecimal weight;
        /** hit / partial / miss */
        private String verdict;
        /** 逐字摘自回答的片段，或 null */
        private String evidence;
        /** ≤20 字的判定说明 */
        private String reason;
    }

    /** 整体维度分（表达结构 / 岗位匹配度）。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Dim {
        /** 0~100 */
        private BigDecimal score;
        /** 支撑该分数的原句 */
        private String evidence;
    }
}
