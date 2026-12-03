package seb.ai.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 地区词典：把「广东省」「珠三角」这类说法展开成城市列表。
 *
 * <p>为什么需要它：{@code job} 表只有 {@code city} 一列，没有省份。
 * 用户问「广东省内有哪些岗位」时，如果解析不出城市条件，检索就等于没有过滤——
 * 拿到哪几条就答哪几条，模型还会自己「推断」成都在广东。展开成城市集合后，
 * 条件可以下推到 SQL，答案的边界就是数据的边界。
 *
 * <p>词典放外部文件（{@code config/job-regions.json}），理由与岗位方向词表一致：
 * 新增城市、改别名都不该重新构建镜像。加载失败不阻塞启动，降级为「不认省份」——
 * 此时行为退回改造前，答案可能跨省，但服务仍然可用。
 */
@Component
public class JobRegionDictionary {

    private static final Logger log = LoggerFactory.getLogger(JobRegionDictionary.class);

    /** 词典路径，支持 classpath: 与 file: 前缀 */
    @Value("${ferry.ai.job-regions:file:./config/job-regions.json}")
    private String location;

    /** 地区名 → 城市列表；别名直接作为键，命中任意别名即展开 */
    private final Map<String, List<String>> aliasToCities = new LinkedHashMap<>();

    /** 地区名 → 展示名（用于日志与回答范围说明） */
    private final Map<String, String> aliasToRegion = new LinkedHashMap<>();

    /**
     * 启动时加载一次。词典变动频率很低，每次提问读盘既慢又可能读到半个 JSON。
     */
    @PostConstruct
    public void load() {
        Resource resource = resolve(location);
        if (resource == null || !resource.exists()) {
            log.error("[job-regions] 地区词典不存在，省份提问将不带地点过滤：{}", location);
            return;
        }
        try (InputStream in = resource.getInputStream()) {
            ObjectMapper mapper = new ObjectMapper()
                    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
            RegionFile file = mapper.readValue(in, RegionFile.class);
            if (file == null || file.regions() == null) {
                log.error("[job-regions] 地区词典格式不对（缺少 regions 数组）：{}", location);
                return;
            }
            for (RegionEntry entry : file.regions()) {
                if (entry == null || entry.aliases() == null || entry.cities() == null) {
                    continue;
                }
                List<String> cities = entry.cities().stream()
                        .filter(c -> c != null && !c.isBlank())
                        .map(String::trim)
                        .toList();
                if (cities.isEmpty()) {
                    continue;
                }
                for (String alias : entry.aliases()) {
                    if (alias == null || alias.isBlank()) {
                        continue;
                    }
                    String key = alias.trim().toLowerCase(Locale.ROOT);
                    aliasToCities.put(key, cities);
                    aliasToRegion.put(key, entry.name() == null ? alias.trim() : entry.name());
                }
            }
            log.info("[job-regions] 已加载 {} 个地区别名，来源 {}", aliasToCities.size(), resource.getDescription());
        } catch (Exception e) {
            log.error("[job-regions] 地区词典解析失败，降级为不认省份：{}", location, e);
        }
    }

    /**
     * 在问句里找地区名。
     *
     * <p>按别名长度从长到短匹配：「广东省」要先于「广东」命中，
     * 否则长别名永远用不上（虽然结果一样，但展示与日志会不一致）。
     *
     * @param text 已转小写的问句
     * @return 命中的地区；没命中返回 null
     */
    public RegionHit match(String text) {
        if (text == null || text.isBlank() || aliasToCities.isEmpty()) {
            return null;
        }
        String bestAlias = null;
        for (String alias : aliasToCities.keySet()) {
            if (text.contains(alias) && (bestAlias == null || alias.length() > bestAlias.length())) {
                bestAlias = alias;
            }
        }
        if (bestAlias == null) {
            return null;
        }
        return new RegionHit(aliasToRegion.get(bestAlias), aliasToCities.get(bestAlias));
    }

    /**
     * 解析资源：先按 file:，再按 classpath:。找不到返回 null。
     *
     * @param path 配置的路径
     * @return 资源
     */
    private Resource resolve(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        Resource resource = path.startsWith("classpath:")
                ? new ClassPathResource(path.substring("classpath:".length()))
                : new FileSystemResource(path.replace("file:", ""));
        return resource.exists() ? resource : null;
    }

    /**
     * 命中的地区。
     *
     * @param region 展示名，如「广东」
     * @param cities 展开后的城市列表
     */
    public record RegionHit(String region, List<String> cities) {
    }

    /** 词典文件结构 */
    private record RegionFile(List<RegionEntry> regions) {
    }

    /** 单条地区配置 */
    private record RegionEntry(String name, List<String> aliases, List<String> cities) {
    }
}
