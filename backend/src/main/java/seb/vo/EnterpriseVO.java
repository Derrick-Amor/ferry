package seb.vo;

import lombok.Data;
import seb.entity.Enterprise;

import java.time.LocalDateTime;

/** 企业资料视图（N22/N23）。 */
@Data
public class EnterpriseVO {

    private Long id;
    private Long userId;
    private Long companyId;
    private String enterpriseName;
    private String industry;
    private String scale;
    private String address;
    private String contactPerson;
    private String contactPhone;
    private String description;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public static EnterpriseVO of(Enterprise e) {
        if (e == null) return null;
        EnterpriseVO vo = new EnterpriseVO();
        vo.setId(e.getId());
        vo.setUserId(e.getUserId());
        vo.setCompanyId(e.getCompanyId());
        vo.setEnterpriseName(e.getEnterpriseName());
        vo.setIndustry(e.getIndustry());
        vo.setScale(e.getScale());
        vo.setAddress(e.getAddress());
        vo.setContactPerson(e.getContactPerson());
        vo.setContactPhone(e.getContactPhone());
        vo.setDescription(e.getDescription());
        vo.setCreateTime(e.getCreateTime());
        vo.setUpdateTime(e.getUpdateTime());
        return vo;
    }
}
