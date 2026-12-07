package seb.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * AI 面试轮次（{@code ai_interview_turn}，第 18 张表）。
 *
 * <p>三条必须记住的口径：
 * <ol>
 *   <li>{@code rubric}/{@code gradeJson} 对应 MySQL 的 {@code json} 列，这里用 {@link String} 承接。
 *       刻意<b>不加</b> {@code JacksonTypeHandler}：MyBatis-Plus 的 handler 会把 {@code null}
 *       写成字符串 {@code "null"}，而 {@code "null"} 不是合法 JSON，写库直接报 3140。
 *       用 String 就是让「null 就是 null」，同时保留 MySQL 对 JSON 合法性的校验。</li>
 *   <li>未答与「答了空」靠 {@code answer IS NULL} 区分，不看 {@code answerChars}——
 *       后者是展示与门槛用的派生值，默认 0，不代表未答。</li>
 *   <li>{@code ask_back} 轮的 {@code rubric} 必须是 {@code []} 而不是 {@code null}：
 *       QA 用 {@code JSON_LENGTH()} 区分，两者分别是 0 与 NULL。</li>
 * </ol>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("ai_interview_turn")
public class AiInterviewTurn {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long interviewId;
    /** 会话内序号，从 1 递增；(interviewId, seq) 唯一 */
    private Integer seq;
    /** self_intro / project / tech / match / ask_back */
    private String topic;
    /** 追问指向的主问题 seq；null 表示主问题 */
    private Integer parentSeq;
    private String question;
    /** 考察点 JSON：[{code,point,weight}]，3~4 个，weight 合计 1.0；ask_back 为 [] */
    private String rubric;
    /** 回答原文；null 表示未答 */
    private String answer;
    /** 去空白后的字数 */
    private Integer answerChars;
    // answer_time 列仍在库里、仍由 AiInterviewTurnMapper#markAnswered 的原生 SQL 写入，
    // 但 Java 侧从未读取它（无 getter 调用点），故不在此映射实体字段。
    // 将来要把「作答耗时」展示到报告里时，再把字段加回来并补读取点。
    /** 仅 ask_back：AI 依据 JD 给出的回答 */
    private String aiReply;
    /** 1 参与评分 / 0 不参与（ask_back 恒 0） */
    private Integer counted;
    /** 1 被「换一题」作废，不进报告 */
    private Integer voided;
    /** 0 未评估 / 1 已评估 / 2 评估失败 */
    private Integer gradeStatus;
    /** 逐点判定与三维分 JSON */
    private String gradeJson;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
