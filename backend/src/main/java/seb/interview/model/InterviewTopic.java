package seb.interview.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 五个主题位（固定顺序：自我介绍 → 项目深挖 → 技术基础 → 岗位匹配 → 反问）。
 *
 * <p>顺序是产品口径（P0-2），不从前端传入——前端能传顺序就能篡改顺序。
 * 中文标签与 PRD 文案逐字一致，前端直接展示，不再自己维护一份映射。
 */
public enum InterviewTopic {

    /** 自我介绍 */
    SELF_INTRO("self_intro", "自我介绍"),
    /** 项目深挖 */
    PROJECT("project", "项目深挖"),
    /** 技术基础 */
    TECH("tech", "技术基础"),
    /** 岗位匹配 */
    MATCH("match", "岗位匹配"),
    /** 反问（不计分，AI 依据 JD 回答） */
    ASK_BACK("ask_back", "反问");

    private final String code;
    private final String label;

    InterviewTopic(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /**
     * 按代码取枚举，未知代码返回 null（不抛异常：库里的脏数据不该把整场面试打断）。
     *
     * @param code 主题代码
     * @return 枚举值或 null
     */
    public static InterviewTopic of(String code) {
        if (code == null) {
            return null;
        }
        for (InterviewTopic t : values()) {
            if (t.code.equals(code)) {
                return t;
            }
        }
        return null;
    }

    /**
     * 主题中文标签。
     *
     * @param code 主题代码
     * @return 标签；未知代码原样返回，null 返回空串
     */
    public static String labelOf(String code) {
        InterviewTopic t = of(code);
        return t == null ? (code == null ? "" : code) : t.label;
    }

    /**
     * 全部主题位，按固定顺序。
     *
     * @return 有序列表
     */
    public static List<InterviewTopic> ordered() {
        List<InterviewTopic> list = new ArrayList<>(values().length);
        for (InterviewTopic t : values()) {
            list.add(t);
        }
        return list;
    }

    /**
     * 下一个还没出过题的主题位。
     *
     * @param asked 已经出过题的主题代码集合（含被作答的与仍在待答的）
     * @return 下一个主题位；五个都出过则 null
     */
    public static InterviewTopic nextUnasked(Set<String> asked) {
        for (InterviewTopic t : values()) {
            if (asked == null || !asked.contains(t.code)) {
                return t;
            }
        }
        return null;
    }

    /**
     * 是否计分主题位（反问轮不计分）。
     *
     * @return true 表示参与三维分
     */
    public boolean scoreable() {
        return this != ASK_BACK;
    }
}
