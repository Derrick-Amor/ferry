package seb.vo;

import lombok.Data;
import seb.entity.Job;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 岗位对外视图。
 *
 * <p>为什么不让 Service 直接返回实体：实体是<b>表结构</b>的映射，接口是<b>契约</b>。
 * 两者绑死之后，加一个只给内部用的列（比如某个统计字段、某个软删标记），
 * 就会自动出现在 API 响应里；改个列名，前端跟着挂。VO 把这条线切断。
 *
 * <p>字段与 {@link Job} 目前一一对应、连名字都一样，所以 JSON 形状不变——
 * 这是刻意的：这次改造只换类型，不动契约，前端与既有接口用例无需改动。
 * 以后要新增字段（比如「是否已收藏」），加在这里而不是实体上。
 */
@Data
public class JobVO {

    private Long id;

    private String jobName;

    private Long companyId;

    private String companyName;

    private String jobCategory;

    private BigDecimal salaryMin;

    private BigDecimal salaryMax;

    private String city;

    private String education;

    private String experience;

    private String description;

    private Integer applyCount;

    private Integer collectCount;

    private LocalDateTime listTime;

    private Integer status;

    /** 软删标记：0 正常 / 1 已删除（管理端列表据此显示「已删除」并提供恢复） */
    private Boolean deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * 当前用户是否已收藏。
     *
     * <p>列表接口不填（恒为 false），只有详情接口会按登录用户回填——
     * 为了一个按钮状态给列表每一条都查一次收藏表，不值得。
     */
    private Boolean collected;

    /**
     * 实体转视图。
     *
     * @param job 实体；为 null 时返回 null
     * @return 视图对象
     */
    public static JobVO of(Job job) {
        if (job == null) {
            return null;
        }
        JobVO vo = new JobVO();
        vo.setId(job.getId());
        vo.setJobName(job.getJobName());
        vo.setCompanyId(job.getCompanyId());
        vo.setCompanyName(job.getCompanyName());
        vo.setJobCategory(job.getJobCategory());
        vo.setSalaryMin(job.getSalaryMin());
        vo.setSalaryMax(job.getSalaryMax());
        vo.setCity(job.getCity());
        vo.setEducation(job.getEducation());
        vo.setExperience(job.getExperience());
        vo.setDescription(job.getDescription());
        vo.setApplyCount(job.getApplyCount());
        vo.setCollectCount(job.getCollectCount());
        vo.setListTime(job.getListTime());
        vo.setStatus(job.getStatus());
        vo.setDeleted(job.getDeleted() != null && job.getDeleted() == 1);
        vo.setCreateTime(job.getCreateTime());
        vo.setUpdateTime(job.getUpdateTime());
        // 默认未收藏：列表接口不查收藏表，详情接口会覆盖这个值
        vo.setCollected(false);
        return vo;
    }
}
