package seb.ai.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;
import seb.ai.dto.AssistantChatDTO;
import seb.ai.model.ChunkHit;
import seb.ai.model.JobCriteria;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 历史裁剪的单测。
 *
 * <p>这块出过真 bug（HANDOFF §18）：助教正常回答 600~1700 字，
 * 而单条历史上限钉在 1000 字，等于「问两轮必炸一次」。
 * 现在的规则是按总字符预算裁剪，<b>从最旧的丢</b>，
 * 并且最后一轮无条件保留——否则追问会直接断片。
 */
class AssistantServiceImplTest {

    private AssistantServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AssistantServiceImpl();
    }

    @Test
    @DisplayName("空历史返回空列表")
    void emptyHistory() {
        assertThat(service.toMessages(null, false)).isEmpty();
        assertThat(service.toMessages(List.of(), false)).isEmpty();
    }

    @Test
    @DisplayName("预算内全部保留，且还原成时间正序")
    void keepsAllWithinBudget() {
        budget(1000);

        List<Message> messages = service.toMessages(List.of(
                turn("user", "第一个问题"),
                turn("assistant", "第一个回答"),
                turn("user", "第二个问题")), false);

        assertThat(messages).hasSize(3);
        assertThat(messages.get(0)).isInstanceOf(UserMessage.class);
        assertThat(messages.get(1)).isInstanceOf(AssistantMessage.class);
        assertThat(messages.get(2).getText()).isEqualTo("第二个问题");
    }

    @Test
    @DisplayName("超出预算时从最旧的丢，最近的一轮必须留下")
    void dropsOldestWhenOverBudget() {
        budget(100);   // 三条各 60 字，最多装得下一条

        List<Message> messages = service.toMessages(List.of(
                turn("user", "a".repeat(60)),
                turn("assistant", "b".repeat(60)),
                turn("user", "c".repeat(60))), false);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).getText()).as("留下的必须是最新那条").isEqualTo("c".repeat(60));
    }

    @Test
    @DisplayName("最后一条本身超预算也要留下，宁可超一点也不丢上下文")
    void alwaysKeepsLastTurnEvenIfTooLong() {
        budget(10);

        List<Message> messages = service.toMessages(List.of(
                turn("user", "x".repeat(500))), false);

        assertThat(messages).hasSize(1);
    }

    @Test
    @DisplayName("空白内容跳过，不占预算也不生成消息")
    void skipsBlankTurns() {
        budget(1000);

        List<Message> messages = service.toMessages(List.of(
                turn("user", "有效问题"),
                turn("assistant", "   "),
                turn("user", "")), false);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).getText()).isEqualTo("有效问题");
    }

    @Test
    @DisplayName("岗位链路剥掉 [1][2]，学习答疑保留（可能是代码里的下标）")
    void stripsCitationsOnlyWhenAsked() {
        budget(1000);
        List<AssistantChatDTO.Turn> history = List.of(
                turn("assistant", "星海科技在招后端 [1]，另外还有一家 [2]。"));

        String stripped = service.toMessages(history, true).get(0).getText();
        assertThat(stripped).doesNotContain("[1]").doesNotContain("[2]");
        assertThat(stripped).as("正文不能被连坐删掉").contains("星海科技在招后端").contains("另外还有一家");

        String kept = service.toMessages(history, false).get(0).getText();
        assertThat(kept).contains("[1]").contains("[2]");
    }

    @Test
    @DisplayName("剥引用只作用于助手消息，用户原话不动")
    void stripCitationsLeavesUserMessageIntact() {
        budget(1000);

        List<Message> messages = service.toMessages(List.of(
                turn("user", "arr[1] 为什么会越界？")), true);

        assertThat(messages.get(0).getText()).isEqualTo("arr[1] 为什么会越界？");
    }

    @Test
    @DisplayName("内容两端空白会被 trim")
    void trimsContent() {
        budget(1000);

        List<Message> messages = service.toMessages(List.of(turn("user", "  问题  ")), false);

        assertThat(messages.get(0).getText()).isEqualTo("问题");
    }

    @Test
    @DisplayName("role 不是 assistant 的一律当作用户消息")
    void unknownRoleTreatedAsUser() {
        budget(1000);

        List<Message> messages = service.toMessages(List.of(turn(null, "没写角色")), false);

        assertThat(messages.get(0)).isInstanceOf(UserMessage.class);
    }

    @Test
    @DisplayName("「广东的岗位」算清单，「岗位要求是什么」不算")
    void listingDetection() {
        assertThat(service.isListingQuestion("广东有哪些岗位")).isTrue();
        assertThat(service.isListingQuestion("广东的岗位")).isTrue();
        assertThat(service.isListingQuestion("深圳职位")).isTrue();
        assertThat(service.isListingQuestion("深圳的算法岗位要求是什么")).as("要的是解析，不是枚举").isFalse();
        assertThat(service.isListingQuestion("深圳薪资最高的岗位")).isFalse();
        assertThat(service.isListingQuestion("这个岗位适合应届生吗")).isFalse();
        assertThat(service.isListingQuestion("Java 的多态怎么理解")).isFalse();
    }

    // ------------------------------------------------------ 列清单（确定性拼装）

    @Test
    @DisplayName("列清单把每一条都写出来，并按城市分组、编号连续")
    void listAnswerCoversEveryRecord() {
        List<ChunkHit> hits = List.of(
                jobHit("智联 · 前端架构师", "深圳", "30000-45000 元/月"),
                jobHit("智联 · RAG 应用工程师", "深圳", "22000-38000 元/月"),
                jobHit("南方数智 · Go 后端开发工程师", "广州", "20000-32000 元/月"));

        String text = service.buildJobListAnswer(service.groupByCity(hits), criteria("广东"), 3);

        assertThat(text).contains("广东目前在架的岗位共 3 条");
        assertThat(text).contains("深圳 2 条 · 广州 1 条");
        assertThat(text).contains("[1]").contains("[2]").contains("[3]");
        assertThat(text).contains("智联 · 前端架构师").contains("智联 · RAG 应用工程师")
                .contains("南方数智 · Go 后端开发工程师");
        assertThat(text).as("条数给全了就不能说「还有更多」").contains("以上是全部 3 条");
        assertThat(text.indexOf("**深圳**")).as("条数多的城市排前面").isLessThan(text.indexOf("**广州**"));
    }

    @Test
    @DisplayName("候选多于展开条数时说明还有多少，不假装列全")
    void listAnswerStatesRemainingWhenTruncated() {
        List<ChunkHit> hits = List.of(
                jobHit("智联 · 前端架构师", "深圳", "30000-45000 元/月"),
                jobHit("南方数智 · Go 后端开发工程师", "广州", "20000-32000 元/月"));

        String text = service.buildJobListAnswer(hits, criteria("广东"), 13);

        assertThat(text).contains("共 13 条");
        assertThat(text).contains("另有 11 条没有展开");
        assertThat(text).doesNotContain("以上是全部");
    }

    @Test
    @DisplayName("城市缺失不产生 null 分组")
    void listAnswerHandlesMissingCity() {
        ChunkHit hit = jobHit("某公司 · 某岗位", null, null);
        String text = service.buildJobListAnswer(List.of(hit), new JobCriteria(), 1);

        assertThat(text).contains("城市未填").contains("全部城市目前在架的岗位共 1 条");
        assertThat(text).doesNotContain("null");
    }

    private static JobCriteria criteria(String city) {
        JobCriteria criteria = new JobCriteria();
        criteria.setCity(city);
        criteria.getCities().add("深圳");
        criteria.getCities().add("广州");
        return criteria;
    }

    private static ChunkHit jobHit(String title, String city, String salary) {
        ChunkHit hit = new ChunkHit();
        hit.setTitle(title);
        hit.setCity(city);
        hit.setSalary(salary);
        hit.setJobId(1L);
        return hit;
    }

    private void budget(int chars) {
        ReflectionTestUtils.setField(service, "historyCharBudget", chars);
    }

    private static AssistantChatDTO.Turn turn(String role, String content) {
        AssistantChatDTO.Turn turn = new AssistantChatDTO.Turn();
        turn.setRole(role);
        turn.setContent(content);
        return turn;
    }
}
