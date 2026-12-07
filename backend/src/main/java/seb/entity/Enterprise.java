package seb.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 企业资料（V6）：{@code user.role=3} 账号的档案，与 user 一对一。
 *
 * <p>为什么不复用 {@code company}：company 是「职位的公司信息」（一个公司可有多条职位、
 * 也可能没有企业账号）；enterprise 是「谁在用这个账号招聘」。两者混一张表会让
 * 「一个账号管多家公司」和「一家公司多个账号」都表达不出来。
 *
 * <p>{@code companyId} 是可选桥接：把企业账号绑定到已存在的 company 行，
 * 历史职位的 {@code job.company_id} 一律不动。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("enterprise")
public class Enterprise {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long companyId;
    private String enterpriseName;
    private String industry;
    private String scale;
    private String address;
    private String logo;
    private String contactPerson;
    private String contactPhone;
    private String description;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
