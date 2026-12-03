package seb.ai.model;

import lombok.Data;
import seb.entity.Job;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 从自然语言里解析出来的岗位硬条件。
 *
 * <p>为什么要单独抽出来：城市、方向、经验这类字段是<b>精确条件</b>，
 * 交给向量和重排去“理解”会出错。实测「杭州 后端开发 岗位」对杭州的
 * 运维、大数据岗能打出 0.81 的高分——模型觉得「都在杭州、都算技术岗，挺相关」，
 * 但用户问的是后端，运维岗就是不符合。
 *
 * <p>所以岗位咨询的链路是「结构化过滤 → 语义排序」：
 * 先用硬条件把候选集缩小到真正符合的记录，再让向量与重排决定先讲哪一条。
 * 条件命中却一条记录都没有时，就是「没有符合条件的岗位」，
 * 这比让模型对着不相关的岗位强行解释要诚实得多。
 *
 * <p><b>为什么城市是集合而不是一个字符串。</b> 用户会说「广东省内」，
 * 也会说「广州和深圳都看看」。省份不是 {@code job.city} 里的取值，
 * 必须先展开成一组城市才能下推到 SQL；只留一个城市字段时，
 * 「广东省内有哪些岗位」等于没有任何条件，检索会把成都的岗位也端上来，
 * 模型再自己判断「成都在广东」——那是它编的，不是库里写的。
 */
@Data
public class JobCriteria {

    /** 城市或地区展开后的城市集合；为空表示不限 */
    private Set<String> cities = new LinkedHashSet<>();

    /**
     * 用户原话里出现的城市/地区名，仅用于展示。
     *
     * <p>例如用户问「广东省」，这里放「广东省」，{@link #cities} 放
     * 广东下辖且库里真有岗位的城市。展示要还原用户的说法，
     * 过滤要用展开后的城市集合，两者不能混。
     */
    private String city;

    /** 岗位方向集合，如「后端开发」；为空表示不限 */
    private Set<String> categories = new LinkedHashSet<>();

    /** 经验要求，如「应届」；为空表示不限 */
    private String experience;

    /** 是否只要实习岗（用户问「实习」时置 true） */
    private boolean internOnly;

    /**
     * 是否解析出了任何硬条件。
     *
     * @return true 表示这是一次「带条件筛选」的提问
     */
    public boolean hasAny() {
        return !cities.isEmpty()
                || (city != null && !city.isBlank())
                || !categories.isEmpty()
                || (experience != null && !experience.isBlank())
                || internOnly;
    }

    /**
     * 是否限定了城市/地区。
     *
     * @return true 表示有地点条件
     */
    public boolean hasCityCondition() {
        return !cities.isEmpty() || (city != null && !city.isBlank());
    }

    /**
     * 判断一条职位是否满足全部已解析的条件。
     *
     * <p>城市优先用展开后的集合；测试或老调用方只填了 {@link #city} 时，
     * 退回单值精确比较，行为与改造前一致。
     *
     * @param job 职位
     * @return true 表示符合
     */
    public boolean matches(Job job) {
        if (job == null) {
            return false;
        }
        if (!cities.isEmpty()) {
            if (job.getCity() == null || !cities.contains(job.getCity().trim())) {
                return false;
            }
        } else if (city != null && !city.isBlank() && !city.equals(job.getCity())) {
            return false;
        }
        if (!categories.isEmpty()) {
            String category = job.getJobCategory() == null ? "" : job.getJobCategory();
            boolean hit = categories.stream().anyMatch(category::contains);
            if (!hit) {
                return false;
            }
        }
        if (experience != null && !experience.isBlank()) {
            String exp = job.getExperience() == null ? "" : job.getExperience();
            if (!exp.contains(experience)) {
                return false;
            }
        }
        if (internOnly) {
            String name = job.getJobName() == null ? "" : job.getJobName();
            if (!name.contains("实习")) {
                return false;
            }
        }
        return true;
    }

    /**
     * 便于日志与调试的可读形式。
     *
     * @return 形如「city=广东省(深圳/广州), categories=[后端开发], experience=应届」
     */
    @Override
    public String toString() {
        String cityText;
        if (cities.isEmpty()) {
            cityText = city == null ? "-" : city;
        } else if (city != null && !city.isBlank() && !cities.contains(city)) {
            cityText = city + "(" + String.join("/", cities) + ")";
        } else {
            cityText = String.join("/", cities);
        }
        return String.format(Locale.ROOT, "city=%s, categories=%s, experience=%s, internOnly=%s",
                cityText,
                categories.isEmpty() ? "-" : categories,
                experience == null ? "-" : experience,
                internOnly);
    }
}
