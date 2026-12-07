package seb.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
public class CourseApplyDTO {

    @NotBlank(message = "课程名称不能为空")
    @Size(max = 50, message = "课程名称不能超过50个字符")
    private String courseName;

    /**
     * 课程类型：1理论 2实训 3认证 4实战项目 5公开课 6直播课 7企业内训 8竞赛训练。
     *
     * <p>取值范围必须与 {@code GET /api/meta/course-types} 返回的清单一致。
     * 允许为 null（历史调用方不传时按 1 处理），但传了就不能越界——
     * 越界值以前会一路落到 {@code chk_course_type} 上变成 500，
     * V3 把 CHECK 放宽到 1~8 之后，9 之类的值仍需在这一层挡下来（400 而不是 500）。
     */
    @Min(value = 1, message = "课程类型不合法")
    @Max(value = 8, message = "课程类型不合法")
    private Integer courseType;

    @Size(max = 50, message = "技术体系不能超过50个字符")
    private String techSystem;

    @Size(max = 50, message = "技术方向不能超过50个字符")
    private String techDirection;

    /**
     * 技术体系多选（B3）：≥1 个，载体是 {@code course_tag(tag_type='system')}。
     *
     * <p>与 {@link #techSystem} 并存是为了兼容旧调用方：新前端传数组，
     * 旧接口用例传单值，Service 侧统一归一化成一个列表。
     */
    private List<String> techSystems;

    /** 技术方向多选（B3）：0~3 个。 */
    private List<String> techDirections;

    @Size(max = 20, message = "课程等级不能超过20个字符")
    private String courseLevel;

    /**
     * 是否免费：1 = 免费，0 = 付费（与代码口径一致，V1 的列注释是反的，V3 已修正）。
     *
     * <p>只接受 0/1：其他值以前会撞 {@code chk_course_free} 变成 500。
     * 注意这里只管取值合法，「免费时价格必须为 0」由 Service 强制写成 0，
     * 因为那是语义一致性，不是单字段校验能表达的（跨字段校验写在这里会让
     * 历史调用方在没传 price 时莫名其妙报错）。
     */
    @Min(value = 0, message = "是否免费只能是 0 或 1")
    @Max(value = 1, message = "是否免费只能是 0 或 1")
    private Integer isFree;

    @DecimalMin(value = "0.00", message = "价格不能小于0")
    @DecimalMax(value = "30000.00", message = "价格不能超过30000")
    private BigDecimal price;

    @Size(max = 255, message = "封面图片地址过长")
    private String coverImage;

    @Size(max = 2000, message = "课程描述不能超过2000个字符")
    private String description;

    @Size(max = 500, message = "申请理由不能超过500个字符")
    private String reason;

    /**
     * 章节列表（D3）。
     *
     * <p>上限 200：单章正文最大 5 万字，无上限时一份超大表单会把整段 JSON 塞进
     * {@code course.pending_payload}（mediumtext，16MB），撑爆后是数据库层 500。
     * 200 章对课程足够，且 200 × 5 万字仍留有两个数量级的余量。
     */
    @Size(max = 200, message = "章节数量不能超过 200")
    @Valid
    private List<ChapterItem> chapters;

    @Data
    public static class ChapterItem {
        @Size(max = 100, message = "章节名称不能超过100个字符")
        private String chapterName;

        /** 1视频 2图文 3图片 4附件；不传时按「有视频地址即视频，否则图文」推断（兼容旧调用方） */
        @Min(value = 1, message = "章节内容类型不合法")
        @Max(value = 4, message = "章节内容类型不合法")
        private Integer contentType;

        /** 图文正文（Markdown），仅 type=2 使用 */
        @Size(max = 50000, message = "图文正文不能超过50000个字符")
        private String content;

        /** 图片/附件地址，type=3/4 使用 */
        @Size(max = 500, message = "文件地址过长")
        private String fileUrl;

        @Size(max = 255, message = "文件名过长")
        private String fileName;

        @Min(value = 0, message = "文件大小不合法")
        private Long fileSize;

        /**
         * 章节时长（秒）。
         *
         * <p>全站统一「秒」（S-3），1 秒 ~ 4 小时。上限对齐 PRD A-S3-3：
         * 申请页填 241（分钟）= 14460 秒必须被拒，所以上限取 14400（240 分钟）。
         * 若取 86400（24 小时），241 分钟会被放行，断言直接红。
         */
        @Min(value = 1, message = "章节时长必须在 1 秒到 4 小时之间")
        @Max(value = 14400, message = "章节时长必须在 1 秒到 4 小时之间")
        private Integer duration;

        /**
         * 视频真实时长（秒，选填）：前端用 {@code <video>.duration} 读到后回填。
         *
         * <p>与 {@link #duration} 相差超过 5 秒就拒绝（A-T3-3）：两者对不上时，
         * 「播到 90% 算完成」的分母就是错的。老调用方不传时不校验（向后兼容）。
         */
        @Min(value = 1, message = "视频时长必须在 1 秒到 4 小时之间")
        @Max(value = 14400, message = "视频时长必须在 1 秒到 4 小时之间")
        private Integer videoDuration;

        @Size(max = 255, message = "视频地址过长")
        private String videoUrl;
    }
}
