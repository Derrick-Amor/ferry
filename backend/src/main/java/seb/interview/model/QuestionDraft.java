package seb.interview.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次出题的产物：题干 + 考察点 + 它是主问题还是追问。
 *
 * <p>{@code fallbackUsed=true} 表示这是备用题库里的题（模型两次都失败），
 * 该标记会一路透传到 SSE 的 {@code meta} 与 {@code done}，让 QA 能区分「模型出的题」
 * 与「兜底出的题」——A13 就是靠这个标记断言降级路径跑通的。
 */
@Data
public class QuestionDraft {

    /** 题干全文 */
    private String question;
    /** 考察点，3~4 个，weight 合计 1.00；ask_back 轮为空列表 */
    private List<RubricPoint> points = new ArrayList<>();
    /** 是否来自备用题库 */
    private boolean fallbackUsed;
    /** 是否追问 */
    private boolean followup;
    /** 追问指向的主问题 seq */
    private Integer parentSeq;
    /** 追问原因：too_short / all_miss */
    private String followupReason;
}
