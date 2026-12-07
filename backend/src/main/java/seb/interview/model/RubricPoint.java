package seb.interview.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 考察点：{@code {code, point, weight}}。
 *
 * <p>{@link #normalize(List)} 是唯一允许改权重的地方，也是 A2 的守门人：
 * 权重和不是 1.00 的题一旦落库，报告的分母就永久错了，而且没有任何报错。
 * 所以「归一化必须在 INSERT 之前跑」写在这里，而不是靠调用方自觉。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RubricPoint {

    /** lower_snake_case，同一题内唯一，用于评分结果对齐 */
    private String code;
    /** 可判定的考察点描述，写成「能说出…/能给出…」 */
    private String point;
    /** 权重，归一化后合计必须为 1.00（两位小数） */
    private BigDecimal weight;

    /** 每题考察点数量上限（PRD A2：3~4 个） */
    public static final int MAX_POINTS = 4;

    /** 每题考察点数量下限 */
    public static final int MIN_POINTS = 3;

    /** 权重和允许的浮点误差（题库校验与归一化前后都用它） */
    private static final BigDecimal TOLERANCE = new BigDecimal("0.011");

    /**
     * 把一组考察点归一化：去掉无效项、按 code 去重、权重精确凑到 1.00。
     *
     * <p>算法是「先按比例取整到分，再把残差补给第一个点」。以三个 0.3 为例：
     * 33.33 分 → 各取 33 分，残差 1 分补第一个，得到 0.34/0.33/0.33，合计恰好 100 分。
     * 这样无论模型给出什么权重（0.4/0.3/0.3、0.5/0.3/0.2、甚至全 0），
     * 落库的权重和恒为 1.00，报告的分母永远可复算。
     *
     * @param raw 原始考察点（可为 null）
     * @return 归一化后的新列表；无有效点时返回空列表
     */
    public static List<RubricPoint> normalize(List<RubricPoint> raw) {
        if (raw == null || raw.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, RubricPoint> unique = new LinkedHashMap<>();
        for (RubricPoint p : raw) {
            if (p == null) {
                continue;
            }
            String code = trimToNull(p.getCode());
            String point = trimToNull(p.getPoint());
            if (code == null || point == null) {
                continue;
            }
            if (unique.containsKey(code)) {
                continue;
            }
            RubricPoint clean = new RubricPoint(code, point, p.getWeight());
            unique.put(code, clean);
            if (unique.size() >= MAX_POINTS) {
                break;
            }
        }
        List<RubricPoint> points = new ArrayList<>(unique.values());
        if (points.isEmpty()) {
            return points;
        }

        BigDecimal sum = BigDecimal.ZERO;
        for (RubricPoint p : points) {
            if (p.getWeight() == null || p.getWeight().signum() < 0) {
                p.setWeight(BigDecimal.ZERO);
            }
            sum = sum.add(p.getWeight());
        }

        int n = points.size();
        int[] cents = new int[n];
        int used = 0;
        for (int i = 0; i < n; i++) {
            if (sum.signum() <= 0) {
                // 模型给了一堆 0：平均分，仍然要凑到 1.00
                cents[i] = BigDecimal.valueOf(100L)
                        .divide(BigDecimal.valueOf(n), 0, RoundingMode.DOWN).intValue();
            } else {
                cents[i] = points.get(i).getWeight()
                        .multiply(BigDecimal.valueOf(100L))
                        .divide(sum, 0, RoundingMode.HALF_UP).intValue();
            }
            used += cents[i];
        }
        int residual = 100 - used;
        if (n > 0) {
            cents[0] = Math.max(0, cents[0] + residual);
        }
        for (int i = 0; i < n; i++) {
            points.get(i).setWeight(BigDecimal.valueOf(cents[i]).movePointLeft(2)
                    .setScale(2, RoundingMode.HALF_UP));
        }
        return points;
    }

    /**
     * 权重合计是否为 1.00（允许 0.01 的误差，兼容题库手写值）。
     *
     * @param points 考察点
     * @return true 表示可用于计分
     */
    public static boolean weightSumOk(List<RubricPoint> points) {
        if (points == null || points.isEmpty()) {
            return false;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (RubricPoint p : points) {
            if (p == null || p.getWeight() == null) {
                return false;
            }
            sum = sum.add(p.getWeight());
        }
        return sum.subtract(BigDecimal.ONE).abs().compareTo(TOLERANCE) <= 0;
    }

    /**
     * 权重合计。
     *
     * @param points 考察点
     * @return 合计值，空列表为 0
     */
    public static BigDecimal sumWeight(List<RubricPoint> points) {
        BigDecimal sum = BigDecimal.ZERO;
        if (points == null) {
            return sum;
        }
        for (RubricPoint p : points) {
            if (p != null && p.getWeight() != null) {
                sum = sum.add(p.getWeight());
            }
        }
        return sum;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * 把库里的 {@code rubric} 列（JSON 数组）解析成考察点列表。
     *
     * <p>解析失败返回空列表而不是抛异常：一条脏 rubric 不该把整场面试打断，
     * 评分服务见到空列表会走「无法评分」的降级路径。
     *
     * @param json 面试 JSON 工具
     * @param raw  rubric 原文
     * @return 考察点；无法解析时为空列表
     */
    public static List<RubricPoint> parse(seb.interview.support.InterviewJson json, String raw) {
        List<RubricPoint> result = new ArrayList<>();
        if (raw == null || raw.isBlank() || json == null) {
            return result;
        }
        com.fasterxml.jackson.databind.JsonNode node = json.readTree(raw);
        if (node == null || !node.isArray()) {
            return result;
        }
        for (com.fasterxml.jackson.databind.JsonNode item : node) {
            RubricPoint p = new RubricPoint();
            p.setCode(item.path("code").asText(null));
            p.setPoint(item.path("point").asText(null));
            if (item.hasNonNull("weight")) {
                p.setWeight(item.get("weight").decimalValue());
            }
            if (p.getCode() != null && p.getPoint() != null) {
                result.add(p);
            }
        }
        return result;
    }
}
