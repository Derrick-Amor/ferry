package seb.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 维护企业资料（N23）。 */
@Data
public class EnterpriseDTO {

    @NotBlank(message = "企业名称不能为空")
    @Size(max = 100, message = "企业名称不能超过 100 个字符")
    private String enterpriseName;

    @Size(max = 50, message = "行业不能超过 50 个字符")
    private String industry;

    @Size(max = 20, message = "规模不能超过 20 个字符")
    private String scale;

    @Size(max = 255, message = "地址不能超过 255 个字符")
    private String address;

    @Size(max = 50, message = "联系人不能超过 50 个字符")
    private String contactPerson;

    @Size(max = 20, message = "联系电话不能超过 20 个字符")
    private String contactPhone;

    @Size(max = 1000, message = "企业简介不能超过 1000 个字符")
    private String description;
}
