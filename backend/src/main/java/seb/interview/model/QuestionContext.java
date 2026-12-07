package seb.interview.model;

import lombok.Builder;
import lombok.Data;
import seb.entity.AiInterviewTurn;

import java.util.ArrayList;
import java.util.List;

/**
 * 出题上下文：提示词需要的一切都从这里取，出题器自己不去查库。
 *
 * <p>这样做的原因是可测：给一个造好的上下文就能单测提示词与校验，
 * 不需要起 MySQL、也不需要 mock 五个 Mapper。
 */
@Data
@Builder
public class QuestionContext {

    /** 会话ID（备用题库的轮转种子要用，保证同场可复现） */
    private Long interviewId;
    /** 岗位名 */
    private String jobName;
    /** 岗位类别（方向词，用于 match 主题与备用题占位符替换） */
    private String jobCategory;
    private String city;
    private String education;
    private String experience;
    /** 岗位描述原文（进提示词前会裁剪） */
    private String jd;
    /** 简历原文，可为空 */
    private String resumeText;

    /** 已答轮次（按 seq 升序，用于生成「已完成的轮次」摘要） */
    @Builder.Default
    private List<AiInterviewTurn> answeredTurns = new ArrayList<>();

    /** 本轮序号 */
    private int seq;
    /** 本轮主题位 */
    private InterviewTopic topic;
    /** 是否追问 */
    private boolean followup;
    /** 追问指向的主问题 seq */
    private Integer parentSeq;
    /** 追问时的上一题题干 */
    private String parentQuestion;
    /** 追问时的上一题回答 */
    private String parentAnswer;
    /** 追问原因：too_short / all_miss */
    private String followupReason;
}
