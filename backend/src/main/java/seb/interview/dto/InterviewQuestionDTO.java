package seb.interview.dto;

import lombok.Data;

/**
 * 出题请求体：{@code {"kind":"auto"}} 或 {@code {"kind":"swap","seq":4}}。
 *
 * <p>刻意<b>不</b>接收 {@code topic}：主题位顺序由服务端按固定顺序推进，
 * 前端能传顺序就能篡改顺序（P0-2）。
 */
@Data
public class InterviewQuestionDTO {

    /** auto（默认）/ swap */
    public static final String KIND_AUTO = "auto";
    /** 显式换题 */
    public static final String KIND_SWAP = "swap";

    /** auto / swap，缺省按 auto 处理 */
    private String kind;
    /** 换题时要作废的轮次序号（只有 kind=swap 时有意义） */
    private Integer seq;

    /**
     * 是否换题请求。
     *
     * @return true 表示 kind=swap
     */
    public boolean swap() {
        return KIND_SWAP.equalsIgnoreCase(kind == null ? "" : kind.trim());
    }

    /**
     * 规范化后的 kind。
     *
     * @return auto 或 swap
     */
    public String normalizedKind() {
        return swap() ? KIND_SWAP : KIND_AUTO;
    }
}
