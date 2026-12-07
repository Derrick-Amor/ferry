package seb.controller;

import seb.common.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 平台元数据（枚举清单）接口。
 *
 * <p>存在意义是消灭「同一份枚举在两个仓库各存一份」：改动前课程类型写死在前端
 * {@code utils/options.js}，后端只有 {@code chk_course_type CHECK (course_type in (1,2))}
 * 这一个数字，两边一旦不同步，用户就能在界面上选到一个注定 500 的选项（T-4）。
 * 现在清单只有后端一份，前端拉不到时退回本地常量兜底。
 *
 * <p>这个接口**不需要鉴权**（见 {@code JwtInterceptor#isPublic}）：注册页/发布页
 * 可能在登录态未知的情况下就要渲染下拉，且返回的是公开的产品信息，不涉及任何用户数据。
 */
@RestController
@RequestMapping("/api/meta")
public class MetaController {

    /**
     * 课程类型清单，顺序即前端 chip 的显示顺序。
     *
     * <p>与 V3 迁移里的 {@code chk_course_type CHECK (course_type BETWEEN 1 AND 8)}、
     * {@code CourseApplyDTO} 的 {@code @Min(1) @Max(8)} 三处必须保持同一套取值。
     * 将来要加第 9 类，三处一起改：这里（对外清单）、DTO（入口校验）、V4+ 迁移（库约束）。
     */
    private static final List<CourseTypeItem> COURSE_TYPES = List.of(
            new CourseTypeItem(1, "理论"),
            new CourseTypeItem(2, "实训"),
            new CourseTypeItem(3, "认证"),
            new CourseTypeItem(4, "实战项目"),
            new CourseTypeItem(5, "公开课"),
            new CourseTypeItem(6, "直播课"),
            new CourseTypeItem(7, "企业内训"),
            new CourseTypeItem(8, "竞赛训练")
    );

    /**
     * 课程类型清单。
     *
     * @return {@code [{value:1,label:"理论"}, …]}，共 8 项
     */
    @GetMapping("/course-types")
    public Result<List<CourseTypeItem>> courseTypes() {
        return Result.ok(COURSE_TYPES);
    }

    /**
     * 技术体系 / 技术方向清单与数量限制（契约 N02）。
     *
     * <p>清单与前端 {@code utils/options.js} 的兜底常量保持一致；真正的真相源在这里，
     * 前端的常量只是接口失败时的兜底。数量限制随清单一起下发，前端不必再写死
     * 「方向最多 3 个」——两边写死同一个数字，改的时候必然漏一处。
     */
    private static final List<String> TECH_SYSTEMS = List.of(
            "Java", "Python", "前端", "大数据", "人工智能", "云计算",
            "网络安全", "嵌入式", "数据库", "测试运维", "移动开发",
            "区块链", "物联网", "游戏开发"
    );

    private static final List<String> TECH_DIRECTIONS = List.of(
            "Web后端", "Web前端", "移动端", "桌面端", "算法", "数据分析",
            "云原生", "DevOps", "信息安全", "嵌入式系统", "游戏引擎", "软件测试"
    );

    @GetMapping("/tags")
    public Result<Map<String, Object>> tags() {
        return Result.ok(Map.of(
                "systems", TECH_SYSTEMS,
                "directions", TECH_DIRECTIONS,
                "limits", Map.of("systemMin", 1, "directionMax", 3)
        ));
    }

    /**
     * 一项枚举值。
     *
     * <p>用 record 而不是另建 VO 类：它就是「值 + 文案」两个字段的只读载体，
     * 没有必要为它单独开一个文件；Jackson 对 record 的支持是原生的，
     * 序列化出来就是 {@code {"value":1,"label":"理论"}}。
     */
    public record CourseTypeItem(Integer value, String label) { }
}
