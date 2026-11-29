package seb.interview.model;

/**
 * 提交回答之后「下一步做什么」。
 *
 * <p>三态与 PRD §5.6 的 {@code nextAction} 一一对应：
 * {@code followup} 再追问一次、{@code next} 进入下一主题位、{@code finish} 五个主题位已走完。
 * 判定与配额都收敛在 {@code InterviewQuestionGenerator#decideFollowup}，
 * 编排层只负责把它翻译成响应字段，不再自己判断第二套规则。
 */
public enum NextAction {

    /** 可以追问 */
    FOLLOWUP("followup"),
    /** 进入下一主题位 */
    NEXT("next"),
    /** 五个主题位都已完成，可以出报告 */
    FINISH("finish");

    private final String code;

    NextAction(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
