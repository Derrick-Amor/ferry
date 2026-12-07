package seb.ai.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import seb.ai.model.JobCriteria;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 合并提问框后的分流规则单测。
 *
 * <p>这层规则决定「允不允许模型自由发挥」，误判的代价不对称：
 * 学习问题被当成岗位问题，用户会收到一句「库里没有相关记录」；
 * 岗位问题被当成学习问题，模型可能编出薪资和公司信息。所以用例重点不在覆盖率，
 * 而在把两类容易混的问法钉死。
 */
class QuestionRouterTest {

    @Test
    @DisplayName("明确的岗位问法走岗位链路")
    void jobQuestions() {
        assertThat(route("北京有哪些 Java 后端岗位？")).isTrue();
        assertThat(route("有没有实习岗位")).isTrue();
        assertThat(route("薪资最高的是哪个")).isTrue();
        assertThat(route("杭州的算法岗招人吗")).isTrue();
        assertThat(route("这家公司还招人吗")).isTrue();
    }

    @Test
    @DisplayName("学习类提问不会被岗位词表误伤")
    void tutorQuestions() {
        assertThat(route("Java 的多态怎么理解？")).isFalse();
        assertThat(route("零基础该先学什么？")).isFalse();
        assertThat(route("索引为什么能加快查询")).isFalse();
        assertThat(route("闭包和匿名内部类有什么区别")).isFalse();
    }

    @Test
    @DisplayName("「简历怎么写」「面试怎么准备」是问方法，不是查岗位")
    void howToQuestionsStayTutor() {
        assertThat(route("实习经历在简历里怎么写")).isFalse();
        assertThat(route("面试怎么准备比较稳")).isFalse();
        assertThat(route("项目经历如何写才不空洞")).isFalse();
    }

    @Test
    @DisplayName("只命中方向词不算岗位问题：Java 会解析成「后端开发」，但这句话在问语法")
    void categoryAloneIsNotEnough() {
        JobCriteria criteria = new JobCriteria();
        criteria.getCategories().add("后端开发");

        assertThat(QuestionRouter.looksLikeJobQuestion("Java 的泛型擦除是什么", criteria, null))
                .isFalse();
    }

    @Test
    @DisplayName("城市 + 方向同时出现，即使没写「岗位」也走岗位链路")
    void cityPlusCategoryIsJob() {
        JobCriteria criteria = new JobCriteria();
        criteria.setCity("北京");
        criteria.getCategories().add("后端开发");

        assertThat(QuestionRouter.looksLikeJobQuestion("北京 后端 应届", criteria, null)).isTrue();
    }

    @Test
    @DisplayName("上一轮引用了具体岗位时，短追问一律按岗位处理")
    void followUpWithContextJobIdsIsJob() {
        assertThat(QuestionRouter.looksLikeJobQuestion("它要求什么学历", new JobCriteria(), List.of(50L)))
                .isTrue();
    }

    @Test
    @DisplayName("弱信号要两个以上才算，单个「应届」多是求职建议")
    void weakWordsNeedTwo() {
        assertThat(route("应届生找工作要注意什么")).isFalse();
        assertThat(route("这家公司的福利和加班情况")).isTrue();
    }

    @Test
    @DisplayName("空问题不判为岗位")
    void blankIsTutor() {
        assertThat(route("")).isFalse();
        assertThat(route("   ")).isFalse();
        assertThat(QuestionRouter.looksLikeJobQuestion(null, new JobCriteria(), null)).isFalse();
    }

    private static boolean route(String question) {
        return QuestionRouter.looksLikeJobQuestion(question, new JobCriteria(), null);
    }
}
