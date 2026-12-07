package seb.ai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import seb.ai.model.JobCriteria;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 岗位条件解析的单测。
 *
 * <p>为什么要专门测它：结构化过滤是岗位链路的<b>唯一硬闸门</b>。
 * 评测里「岗位命中 10/10、拒答 5/5」靠的就是这里解析出的城市与方向，
 * 它一旦漂了，语义分数根本兜不住（命中最低 0.014、应拒答最高 0.020，
 * 两个区间完全重叠，靠阈值分不开）。
 *
 * <p>关键词表用仓库里真实的 {@code config/job-category-keywords.json}，
 * 不是测试夹具：调词的人改完文件，这些断言会立刻告诉他有没有误伤。
 */
class JobQueryParserTest {

    /** 覆写后的取数次数，用来验证城市缓存 */
    private final AtomicInteger cityLoads = new AtomicInteger();

    private JobQueryParser parser;

    @BeforeEach
    void setUp() {
        JobCategoryDictionary dictionary = new JobCategoryDictionary();
        ReflectionTestUtils.setField(dictionary, "location", "file:" + realKeywordFile());
        dictionary.load();
        // 词典加载失败时 keywords 为空，所有方向断言都会静默变成「无命中」，
        // 这里先钉死「表确实读进来了」，避免把加载失败误判成解析正确。
        assertThat(dictionary.size()).as("关键词表应加载成功").isGreaterThan(0);

        parser = new JobQueryParser() {
            @Override
            List<String> loadCities() {
                cityLoads.incrementAndGet();
                return List.of("杭州", "北京");
            }
        };
        JobRegionDictionary regions = new JobRegionDictionary();
        ReflectionTestUtils.setField(regions, "location", "file:" + realRegionFile());
        regions.load();
        assertThat(regions.match("广东省内"))
                .as("地区词典应加载成功，否则省份提问会静默失去地点条件")
                .isNotNull();

        ReflectionTestUtils.setField(parser, "categoryDictionary", dictionary);
        ReflectionTestUtils.setField(parser, "regionDictionary", regions);
    }

    @Test
    @DisplayName("空问题不产生任何条件")
    void blankQuestionHasNoCriteria() {
        for (String q : new String[]{null, "", "   "}) {
            JobCriteria c = parser.parse(q);
            assertThat(c.hasAny()).as("问题=[%s]", q).isFalse();
            assertThat(c.getCity()).isNull();
            assertThat(c.getCategories()).isEmpty();
        }
    }

    @Test
    @DisplayName("城市与方向同时命中")
    void cityAndCategoryHit() {
        JobCriteria c = parser.parse("杭州有没有后端开发的岗位？");

        assertThat(c.getCity()).isEqualTo("杭州");
        assertThat(c.getCategories()).containsExactly("后端开发");
        assertThat(c.hasAny()).isTrue();
    }

    @Test
    @DisplayName("城市没在架岗位涉及的城市里，就不当条件")
    void unknownCityIsNotCriteria() {
        JobCriteria c = parser.parse("成都有后端岗位吗");

        assertThat(c.getCity()).isNull();
        assertThat(c.getCategories()).containsExactly("后端开发");
    }

    @Test
    @DisplayName("「芯片设计」不能被设计方向词吃掉（HANDOFF §13 回归）")
    void chipDesignDoesNotMatchDesigner() {
        JobCriteria c = parser.parse("有没有芯片设计相关的职位？");

        assertThat(c.getCategories())
                .as("「设计」曾把「芯片设计」匹配成 UI/UX 岗，拒答率当场从 5/5 掉到 4/5")
                .doesNotContain("设计");
    }

    @Test
    @DisplayName("明确的设计师问法仍然命中设计方向")
    void explicitDesignerStillMatches() {
        assertThat(parser.parse("有 UI/UX 设计师岗位吗").getCategories()).contains("设计");
        assertThat(parser.parse("交互设计 招人吗").getCategories()).contains("设计");
    }

    @Test
    @DisplayName("关键词按表内顺序优先，长词不被短词抢走")
    void longerKeywordWins() {
        // 表里「数据库」排在「数据」前面，否则「数据库工程师」会被判成大数据
        assertThat(parser.parse("数据库工程师 待遇如何").getCategories())
                .containsExactly("数据存储");
    }

    @Test
    @DisplayName("问省份时展开成城市集合，且只保留库里真有岗位的城市")
    void regionExpandsToKnownCities() {
        JobCriteria c = parserWithCities(List.of("广州", "深圳", "成都")).parse("广东省内有哪些岗位");

        assertThat(c.getCities()).as("展开后的城市用于 SQL 过滤").containsExactlyInAnyOrder("广州", "深圳");
        assertThat(c.getCity()).as("展示要还原用户说法").isEqualTo("广东");
        assertThat(c.hasAny()).isTrue();
    }

    @Test
    @DisplayName("省份展开后，省外岗位不满足条件（成都不能被算作广东）")
    void regionRejectsOutsideCity() {
        JobCriteria c = parserWithCities(List.of("广州", "深圳", "成都")).parse("广东省内有哪些岗位");

        assertThat(c.matches(job("深圳"))).isTrue();
        assertThat(c.matches(job("广州"))).isTrue();
        assertThat(c.matches(job("成都")))
                .as("用户报过「广东省内」把成都列进来，这条断言就是钉子")
                .isFalse();
    }

    @Test
    @DisplayName("问具体城市时优先按城市匹配，不会展开成整个省")
    void cityBeatsRegion() {
        JobCriteria c = parserWithCities(List.of("广州", "深圳")).parse("深圳有哪些岗位");

        assertThat(c.getCities()).containsExactly("深圳");
        assertThat(c.getCity()).isEqualTo("深圳");
    }

    @Test
    @DisplayName("「实习」独占经验条件，且优先于应届")
    void internTakesPrecedence() {
        JobCriteria intern = parser.parse("有实习岗位吗");
        assertThat(intern.isInternOnly()).isTrue();
        assertThat(intern.getExperience()).isNull();

        JobCriteria both = parser.parse("实习生 应届 都可以");
        assertThat(both.isInternOnly()).as("实习比其他经验词更具体，应独占").isTrue();
        assertThat(both.getExperience()).isNull();
    }

    @Test
    @DisplayName("应届 / 校招 / 毕业生 都归到应届")
    void freshGraduateSynonyms() {
        for (String word : new String[]{"应届", "校招", "毕业生"}) {
            JobCriteria c = parser.parse(word + " 岗位");
            assertThat(c.getExperience()).as("词=%s", word).isEqualTo("应届");
            assertThat(c.isInternOnly()).isFalse();
        }
    }

    @Test
    @DisplayName("大小写不敏感")
    void caseInsensitive() {
        assertThat(parser.parse("JAVA 后端").getCategories()).contains("后端开发");
        assertThat(parser.parse("Vue 前端").getCategories()).contains("前端开发");
    }

    @Test
    @DisplayName("城市列表在缓存期内只取一次")
    void cityListIsCached() {
        parser.parse("杭州后端");
        parser.parse("北京前端");
        parser.parse("随便问问");

        assertThat(cityLoads.get()).as("5 分钟内不应重复查库").isEqualTo(1);
    }

    @Test
    @DisplayName("取不到城市时不缓存，下次提问重新取")
    void emptyCityListIsNotCached() {
        JobQueryParser noCity = new JobQueryParser() {
            @Override
            List<String> loadCities() {
                cityLoads.incrementAndGet();
                return List.of();
            }
        };
        ReflectionTestUtils.setField(noCity, "categoryDictionary",
                ReflectionTestUtils.getField(parser, "categoryDictionary"));
        ReflectionTestUtils.setField(noCity, "regionDictionary",
                ReflectionTestUtils.getField(parser, "regionDictionary"));

        noCity.parse("后端岗位");
        noCity.parse("前端岗位");

        assertThat(cityLoads.get())
                .as("空结果若被缓存，新岗位上架后 5 分钟内都检索不到城市条件")
                .isEqualTo(2);
    }

    /** 用指定城市列表构造解析器，并复用已加载的两本词典 */
    private JobQueryParser parserWithCities(List<String> cities) {
        JobQueryParser p = new JobQueryParser() {
            @Override
            List<String> loadCities() {
                return cities;
            }
        };
        ReflectionTestUtils.setField(p, "categoryDictionary",
                ReflectionTestUtils.getField(parser, "categoryDictionary"));
        ReflectionTestUtils.setField(p, "regionDictionary",
                ReflectionTestUtils.getField(parser, "regionDictionary"));
        return p;
    }

    private static seb.entity.Job job(String city) {
        seb.entity.Job job = new seb.entity.Job();
        job.setCity(city);
        return job;
    }

    /**
     * 定位仓库里的真实地区词表。
     *
     * <p>surefire 的工作目录是 {@code backend/}，IDE 里可能是仓库根目录，
     * 所以逐级往上找，找不到就直接失败——宁可测试红，也不能让方向过滤
     * 在「空表」状态下静默通过（HANDOFF §13 的教训）。
     */
    private static String realRegionFile() {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        List<Path> tried = new ArrayList<>();
        for (int i = 0; i < 3 && dir != null; i++, dir = dir.getParent()) {
            Path candidate = dir.resolve("config").resolve("job-regions.json");
            tried.add(candidate);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        throw new IllegalStateException("找不到 config/job-regions.json，试过：" + tried);
    }

    private static String realKeywordFile() {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        List<Path> tried = new ArrayList<>();
        for (int i = 0; i < 3 && dir != null; i++, dir = dir.getParent()) {
            Path candidate = dir.resolve("config").resolve("job-category-keywords.json");
            tried.add(candidate);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        throw new IllegalStateException("找不到 config/job-category-keywords.json，试过：" + tried);
    }
}
