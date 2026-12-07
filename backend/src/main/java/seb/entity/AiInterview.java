package seb.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

//ai面试
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("ai_interview")
public class AiInterview {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long jobId;
    /** 0 待开始 / 1 进行中 / 2 已完成；只允许 InterviewStateService 写 */
    private Integer status;
    /** 总分；旧数据为旧口径（非空答案数 / 总题数 × 100） */
    private BigDecimal score;
    /** 技术准确度 0~100 */
    private BigDecimal techScore;
    /** 表达结构 0~100 */
    private BigDecimal structureScore;
    /** 岗位匹配度 0~100 */
    private BigDecimal matchScore;
    /** 学员粘贴的简历原文，≤8000 字 */
    private String resumeText;
    /** v2 报告 JSON；非空即新报告 */
    private String reportJson;
    /** 冻结列：仅旧版 || 拼接答案，S3 起不再写入 */
    private String result;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 报告完成时间 */
    private LocalDateTime finishTime;
}
