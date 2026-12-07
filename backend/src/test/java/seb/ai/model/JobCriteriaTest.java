package seb.ai.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import seb.entity.Job;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 硬条件匹配的单测。
 *
 * <p>{@link JobCriteria#matches} 决定「这条岗位算不算符合条件」，
 * 也就是「作答还是拒答」的分界线。它错了的后果不是答得不好，
 * 而是答了不该答的（杭州的运维岗配「杭州 后端」这样的问题）。
 */
class JobCriteriaTest {

    @Test
    @DisplayName("没有条件时全部放行")
    void emptyCriteriaMatchesEverything() {
        assertThat(new JobCriteria().matches(job("杭州", "后端开发", "3-5年", "Java 后端"))).isTrue();
    }

    @Test
    @DisplayName("job 为 null 一律不匹配")
    void nullJobNeverMatches() {
        assertThat(new JobCriteria().matches(null)).isFalse();
    }

    @Test
    @DisplayName("城市必须精确相等")
    void cityMustEqualExactly() {
        JobCriteria c = new JobCriteria();
        c.setCity("杭州");

        assertThat(c.matches(job("杭州", "后端开发", "3-5年", "Java 后端"))).isTrue();
        assertThat(c.matches(job("北京", "后端开发", "3-5年", "Java 后端"))).isFalse();
        // 「杭州」与「杭州市」不是同一个写法，不做模糊匹配
        assertThat(c.matches(job("杭州市", "后端开发", "3-5年", "Java 后端"))).isFalse();
    }

    @Test
    @DisplayName("方向是包含关系，任一命中即可")
    void categoryIsSubstringMatch() {
        JobCriteria c = new JobCriteria();
        c.getCategories().add("后端开发");

        assertThat(c.matches(job("杭州", "Java 后端开发", "3-5年", "Java 后端"))).isTrue();
        assertThat(c.matches(job("杭州", "运维", "3-5年", "SRE"))).isFalse();
    }

    @Test
    @DisplayName("多个方向之间是「或」")
    void multipleCategoriesAreOr() {
        JobCriteria c = new JobCriteria();
        c.getCategories().add("大数据");
        c.getCategories().add("数据分析");

        assertThat(c.matches(job("杭州", "数据分析", "3-5年", "BI"))).isTrue();
        assertThat(c.matches(job("杭州", "大数据开发", "3-5年", "Spark"))).isTrue();
        assertThat(c.matches(job("杭州", "前端开发", "3-5年", "Vue"))).isFalse();
    }

    @Test
    @DisplayName("方向字段为 null 时不匹配任何方向条件")
    void nullCategoryFieldMatchesNothing() {
        JobCriteria c = new JobCriteria();
        c.getCategories().add("后端开发");

        assertThat(c.matches(job("杭州", null, "3-5年", "Java 后端"))).isFalse();
    }

    @Test
    @DisplayName("经验是包含关系")
    void experienceIsSubstringMatch() {
        JobCriteria c = new JobCriteria();
        c.setExperience("应届");

        assertThat(c.matches(job("杭州", "后端开发", "应届毕业生", "Java 后端"))).isTrue();
        assertThat(c.matches(job("杭州", "后端开发", "3-5年", "Java 后端"))).isFalse();
    }

    @Test
    @DisplayName("实习只看岗位名里有没有「实习」")
    void internOnlyLooksAtJobName() {
        JobCriteria c = new JobCriteria();
        c.setInternOnly(true);

        assertThat(c.matches(job("杭州", "后端开发", "不限", "后端开发实习生"))).isTrue();
        assertThat(c.matches(job("杭州", "后端开发", "不限", "后端开发工程师"))).isFalse();
    }

    @Test
    @DisplayName("多个条件之间是「与」，全中才匹配")
    void allConditionsMustHold() {
        JobCriteria c = new JobCriteria();
        c.setCity("杭州");
        c.getCategories().add("后端开发");
        c.setExperience("应届");

        assertThat(c.matches(job("杭州", "后端开发", "应届", "Java 后端"))).isTrue();
        assertThat(c.matches(job("北京", "后端开发", "应届", "Java 后端"))).as("城市不符").isFalse();
        assertThat(c.matches(job("杭州", "前端开发", "应届", "Vue"))).as("方向不符").isFalse();
        assertThat(c.matches(job("杭州", "后端开发", "3-5年", "Java 后端"))).as("经验不符").isFalse();
    }

    @Test
    @DisplayName("hasAny 反映是否真的解析出了条件")
    void hasAnyReflectsParsedConditions() {
        assertThat(new JobCriteria().hasAny()).isFalse();

        JobCriteria c = new JobCriteria();
        c.setCity(" ");
        assertThat(c.hasAny()).as("空白城市不算条件").isFalse();

        c.setInternOnly(true);
        assertThat(c.hasAny()).isTrue();
    }

    private static Job job(String city, String category, String experience, String name) {
        Job job = new Job();
        job.setId(1L);
        job.setCity(city);
        job.setJobCategory(category);
        job.setExperience(experience);
        job.setJobName(name);
        return job;
    }
}
