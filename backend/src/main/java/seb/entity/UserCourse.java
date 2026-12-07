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
 * 用户课程学习权（{@code user_course}）。
 *
 * <p><b>这张表是「已购 / 已开通」的唯一真相源</b>（V4 起）。产生途径只有三种，
 * 由 {@code source} 区分，其它任何路径都不许往这里写：
 * <ul>
 *   <li>{@code order} —— 订单支付成功，{@code orderId} 指向来源订单，便于对账；</li>
 *   <li>{@code free} —— 免费课首次开通学习（{@code orderId}/{@code grantReason} 都为空）；</li>
 *   <li>{@code grant} —— 管理员授予（补偿 / 活动 / 迁移修正），{@code grantReason} 写清原因。</li>
 * </ul>
 *
 * <p><b>唯一键不含 {@code deleted}</b>（{@code uk_user_course (user_id, course_id)}）：
 * 重新获得学习权是把 {@code deleted} 翻回 0，不是再插一行。写成「插新行」的话，
 * 表里会堆历史行，而且第二次退课再获得会直接撞唯一键。
 *
 * <p>{@code deleted} 用 {@code Integer} 而不是 {@code Boolean}：V4 里是
 * {@code tinyint}（4 位，允许 0/1 两个值加 CHECK），MyBatis-Plus 只在
 * {@code tinyint(1)} 时才自动映射 Boolean。与 {@code status} / {@code isFree}
 * 的现有写法保持一致，也避免「Boolean 反序列化把 1 当成 true、把别的值当 false」这类静默问题。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("user_course")
public class UserCourse {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long courseId;

    /** {@code order} / {@code free} / {@code grant}，对应 V4 的 {@code chk_user_course_source} */
    private String source;

    /** 来源订单，仅 {@code source=order} 时有值；订单删除时置 NULL（FK ON DELETE SET NULL） */
    private Long orderId;

    /** 授予 / 迁移说明，仅 {@code source=grant} 时有值 */
    private String grantReason;

    /** 0 有效 / 1 已退课或已退款（保留痕迹，不物理删） */
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
