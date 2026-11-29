package seb.interview.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SSE 写出工具：与 {@code AssistantController#send/dispose} 同语义（复制而非抽取）。
 *
 * <p>三条约定与助教链路保持一致：
 * <ol>
 *   <li>所有 {@code data} 都是 JSON（{@code {"text":"…"}}），不推裸文本——答案里的换行会破坏 SSE 行协议；</li>
 *   <li>发送失败不抛异常：客户端断开是常态，不该污染业务日志；</li>
 *   <li>一旦发不出去就置 {@code closed}，后续 {@code delta} 立刻返回 false，让调用方停止推流。</li>
 * </ol>
 *
 * <p><b>关于 Disposable。</b> 面试链路是「模型聚合完再推流」（取舍 1），
 * 推流阶段没有上游 Flux 订阅，因此这里没有 {@code Disposable} 需要 dispose；
 * 模型调用的 Flux 在 {@code InterviewModelGateway} 里由 {@code blockLast} 结束或被 timeout 取消。
 * 客户端断开时唯一要做的事就是停止继续发——由 {@link #send} 的返回值驱动。
 */
public class SseWriter {

    private static final Logger log = LoggerFactory.getLogger(SseWriter.class);

    private final SseEmitter emitter;
    private final int chunkChars;
    private final long intervalMs;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * @param emitter     发射器
     * @param chunkChars  打字机每片字数
     * @param intervalMs  打字机片间隔
     */
    public SseWriter(SseEmitter emitter, int chunkChars, long intervalMs) {
        this.emitter = emitter;
        this.chunkChars = Math.max(1, chunkChars);
        this.intervalMs = Math.max(0L, intervalMs);
    }

    /**
     * 发送一个事件。
     *
     * @param name 事件名
     * @param data 数据（序列化成 JSON）
     * @return true 表示发送成功
     */
    public boolean send(String name, Object data) {
        if (closed.get()) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) {
            // 客户端已断开：后面的 delta 全部没必要再发
            closed.set(true);
            log.debug("[interview] SSE 发送失败（多半是客户端已断开）：{}", e.getMessage());
            return false;
        }
    }

    /**
     * 按片推送题干文本。
     *
     * @param text 题干全文
     * @return true 表示全部推完；false 表示中途断连
     */
    public boolean typewrite(String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        int total = text.length();
        for (int i = 0; i < total; i += chunkChars) {
            String piece = text.substring(i, Math.min(total, i + chunkChars));
            if (!send("delta", Map.of("text", piece))) {
                return false;
            }
            if (intervalMs > 0 && i + chunkChars < total) {
                try {
                    Thread.sleep(intervalMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 正常结束流。
     */
    public void complete() {
        closed.set(true);
        try {
            emitter.complete();
        } catch (Exception e) {
            log.debug("[interview] SSE 结束失败：{}", e.getMessage());
        }
    }

    /**
     * 是否已经断开。
     *
     * @return true 表示不能再发
     */
    public boolean isClosed() {
        return closed.get();
    }
}
