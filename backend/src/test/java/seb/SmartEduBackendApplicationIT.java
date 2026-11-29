package seb;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 全上下文冒烟测试：需要 MySQL / Redis / 模型 Key 同时在位，属集成测试。
 *
 * <p>类名以 {@code IT} 结尾是刻意的：surefire 只认 {@code *Test}，
 * 所以 {@code mvn test} 不会跑它，单元测试那道门才是绿的；
 * 要跑它得先 {@code docker compose up -d} 并把端口暴露给宿主机，再用
 * {@code mvn test -Dtest=SmartEduBackendApplicationIT}。
 *
 * <p>为什么不删：它是唯一一个能证明「整条 Bean 装配链没断」的用例。
 * 之前 {@code OpenAiChatModel} 在空 Key 下构造期抛错（HANDOFF §21），
 * 就是这样一类只有装配起来才暴露的问题。
 */
@SpringBootTest
class SmartEduBackendApplicationIT {

    @Test
    void contextLoads() {
    }

}
