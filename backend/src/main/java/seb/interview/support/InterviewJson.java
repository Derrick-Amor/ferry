package seb.interview.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 面试链路的 JSON 工具：<b>唯一</b>做「去围栏 / 截花括号」的地方。
 *
 * <p>7B 模型的输出有三种常见脏形态：
 * <pre>
 * ```json
 * {"question":"..."}
 * ```
 * 好的，这是题目：{"question":"..."}
 * {"question":"..."}  以下是考察点说明……
 * </pre>
 * 三处各写一套正则必然走样，所以集中在这里：先剥 ``` 围栏，
 * 再取第一个 <code>{</code> 到最后一个 <code>}</code> 之间（或最后一个 <code>]</code>，兼容裸数组），
 * 最后交给 Jackson。解析不出来就返回 null，由调用方决定重试还是降级。
 */
@Component
public class InterviewJson {

    private static final Logger log = LoggerFactory.getLogger(InterviewJson.class);

    private final ObjectMapper objectMapper;

    public InterviewJson(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 裁掉围栏与前后缀，只留 JSON 主体。
     *
     * @param raw 模型原始输出
     * @return JSON 主体；无法定位时返回 null
     */
    public static String stripFence(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        // 去掉 markdown 代码围栏（```json / ```JSON / ```）
        text = text.replace("```json", "").replace("```JSON", "").replace("```", "").trim();
        // 谁先出现就以谁为起点：rubric 是数组（[{...},{...}]），如果先按 '{' 截，
        // 会得到 {"a":1},{"b":2} 这种多个对象拼接的非法 JSON，解析必然失败。
        int objStart = text.indexOf('{');
        int arrStart = text.indexOf('[');
        if (arrStart >= 0 && (objStart < 0 || arrStart < objStart)) {
            int arrEnd = text.lastIndexOf(']');
            if (arrEnd > arrStart) {
                return text.substring(arrStart, arrEnd + 1);
            }
        }
        if (objStart >= 0) {
            int objEnd = text.lastIndexOf('}');
            if (objEnd > objStart) {
                return text.substring(objStart, objEnd + 1);
            }
        }
        return null;
    }

    /**
     * 解析成树。
     *
     * @param raw 模型原始输出
     * @return JSON 树；失败返回 null
     */
    public JsonNode readTree(String raw) {
        String body = stripFence(raw);
        if (body == null) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            log.debug("[interview] JSON 解析失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 解析成对象。
     *
     * @param raw  模型原始输出
     * @param type 目标类型
     * @param <T>  目标类型
     * @return 对象；失败返回 null
     */
    public <T> T parse(String raw, Class<T> type) {
        String body = stripFence(raw);
        if (body == null) {
            return null;
        }
        try {
            return objectMapper.readValue(body, type);
        } catch (Exception e) {
            log.debug("[interview] JSON 转对象失败（{}）：{}", type.getSimpleName(), e.getMessage());
            return null;
        }
    }

    /**
     * 序列化成单行 JSON（写库用；MySQL 的 json 列不接受换行也无所谓，但单行更好比对）。
     *
     * @param value 对象
     * @return JSON 字符串；失败返回 null
     */
    public String write(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            log.warn("[interview] JSON 序列化失败：{}", e.getMessage());
            return null;
        }
    }
}
