package seb.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 助教提问请求。
 *
 * <p>底层的两条链路：
 * <ul>
 *   <li>{@link #SCOPE_TUTOR} 学习答疑：生成式，不检索、不引用、不拒答；</li>
 *   <li>{@link #SCOPE_JOB} 岗位咨询：RAG，只依据系统里的职位记录，查不到就拒答。</li>
 * </ul>
 *
 * <p>{@link #SCOPE_AUTO} 是默认值：用户只有一个提问框，由服务端按问题内容决定走哪条链路。
 * 判定规则见 {@code QuestionRouter}，实际使用的 scope 会在 SSE 的 {@code citations} 事件里回传。
 *
 * <p>多轮上下文由前端携带、后端不落库：{@code history} 只包含最近几轮，
 * 服务端既不做会话管理，也不回写数据库。
 */
@Data
public class AssistantChatDTO {

    public static final String SCOPE_TUTOR = "tutor";
    public static final String SCOPE_JOB = "job";
    /** 自动：按问题内容判定，前端不再让用户选。 */
    public static final String SCOPE_AUTO = "auto";

    /** 问题 */
    @NotBlank(message = "问题不能为空")
    private String question;

    /**
     * 问答类型：tutor 学习答疑 / job 岗位咨询 / auto 自动判定。
     * 缺省按 auto 处理——用户只有一个提问框，不该逼他先选「我要问哪一类」。
     */
    @Pattern(regexp = "tutor|job|auto", message = "scope 只能是 tutor、job 或 auto")
    private String scope;

    /**
     * 场景提示，例如「《Java 基础入门》第 3 章」。
     *
     * <p>只用于学习答疑：让模型知道用户正在学什么，从而挑重点、给例子。
     * 它<b>不是</b>检索过滤条件，也不参与拒答。
     */
    @Size(max = 60, message = "场景提示不能超过 60 字")
    private String context;

    /** 历史对话，按时间正序；最多 24 条（12 轮） */
    @Size(max = 24, message = "只能携带最近 12 轮对话")
    @Valid
    private List<Turn> history;

    /**
     * 上一轮回答引用到的岗位 ID。
     *
     * <p>追问时用：「它要求什么学历？」里的「它」得有个确定对象。前端把上一条回答的
     * {@code citations[].jobId} 去重后带上来（最多 3 个），后端据此把检索范围收敛到
     * 这几条岗位；不带就退回全库检索，老客户端不受影响。
     */
    @Size(max = 3, message = "最多带 3 个上下文岗位")
    private List<Long> contextJobIds;

    /**
     * 一轮对话。
     */
    @Data
    public static class Turn {

        /** 角色：user / assistant */
        @Pattern(regexp = "user|assistant", message = "role 只能是 user 或 assistant")
        private String role;

        /**
         * 内容。
         *
         * <p>这个上限是传输层的保护（防止单条塞进几 MB），不是产品限制：
         * 正常一轮问答远到不了 8000 字。真正的裁剪在服务端按总字符预算做，
         * 见 {@code AssistantServiceImpl#toMessages}。
         */
        @Size(max = 8000, message = "单条历史不能超过 8000 字")
        private String content;
    }
}
