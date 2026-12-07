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
 * 站内通知（V5）：一人一条，只做站内，不做邮件/短信/推送。
 *
 * <p>{@code type} 是封闭枚举（V5 的 {@code chk_notification_type} 兜底）：
 * 新增类型必须走迁移，避免前端出现未知 type 时静默丢消息。
 *
 * <p>列名用 {@code read_flag} 而不是 {@code read}：read 是 MySQL 关键字，
 * 反引号漏一次就是语法错误。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("notification")
public class Notification {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String type;
    private String title;
    private String content;
    /** 关联对象类型：course / job / apply / user */
    private String bizType;
    /** 关联对象ID（多态，不加外键） */
    private Long bizId;
    /** 0 未读 / 1 已读 */
    private Integer readFlag;
    private LocalDateTime readTime;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
