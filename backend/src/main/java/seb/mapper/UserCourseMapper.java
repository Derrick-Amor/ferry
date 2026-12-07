package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import seb.entity.UserCourse;

/**
 * {@code user_course} 的数据访问。
 *
 * <p>除了继承 {@link BaseMapper} 做只读判定，这里只有一个写方法：
 * {@link #grantEnroll}，且只提供**单语句原子 UPSERT**一种写法。
 * 其它判定（有没有学习权）用 Wrapper 的等值查询即可，命中 {@code uk_user_course}；
 * 「重算报名人数」的聚合 SQL 放在 {@link CourseMapper}（写的是 {@code course.enroll_count}）。
 *
 * <p>{@code @MapperScan("seb.mapper")} 已全局扫描，不需要 {@code @Mapper} 注解。
 */
public interface UserCourseMapper extends BaseMapper<UserCourse> {

    /**
     * 授予学习权（复活式 UPSERT），返回是否「本次真的让该用户获得了学习权」。
     *
     * <p><b>必须是单语句，不能写成「先查 → 无行则 INSERT」</b>：
     * 同一用户对同一门课有两笔不同订单并发支付时，两个事务的订单 CAS 都会成功
     * （不同订单行互不冲突），随后两边都可能读到「user_course 不存在」而同时 INSERT，
     * 后者撞 {@code uk_user_course} 报 1062 → 整笔交易回滚，
     * 表现为「钱扣了、购买失败」。单语句 UPSERT 时第二个退化成 UPDATE，天然幂等。
     *
     * <p>SQL 里三个坑（架构师在 MySQL 8.0.46 真库实测过，别改顺序/别名）：
     * <ol>
     *   <li>{@code AS new} 行别名之后，已有行的列必须写全 {@code `user_course`.\`列名\`}，
     *       裸写 {@code deleted} 会报 {@code ERROR 1052 Column 'deleted' ... is ambiguous}；</li>
     *   <li>{@code ON DUPLICATE KEY UPDATE} 的 SET 子句<b>从左到右求值</b>：
     *       三个 {@code IF(user_course.deleted = 1, ...)} 必须排在 {@code deleted = 0} <b>之前</b>。
     *       写反了复活时 {@code source}/{@code order_id} 不会被改写，且不报错、
     *       affectedRows 仍是 2，属于最难查的静默失败；</li>
     *   <li>{@code VALUES()} 在 8.0.20+ 已废弃，这里用 {@code AS new} 行别名。</li>
     * </ol>
     *
     * <p>{@code IF} 的业务含义：只有「复活软删行」时才覆盖来源；本来就有有效学习权
     * （{@code deleted=0}）的人再被开通一次，来源保持原值——否则「先免费开通、
     * 后买课」会被一次免费开通把 {@code source=order} 洗成 {@code free}，退款判断就废了。
     *
     * <p>返回值语义（依赖 MySQL 的 affectedRows）：
     * <table border="1">
     *   <caption>实测三档</caption>
     *   <tr><th>前置状态</th><th>affectedRows</th><th>返回</th><th>结果</th></tr>
     *   <tr><td>无行</td><td>1</td><td>true</td><td>INSERT，来源正确</td></tr>
     *   <tr><td>有行 deleted=1</td><td>2</td><td>true</td><td>复活，来源被改写</td></tr>
     *   <tr><td>有行 deleted=0 且四字段都没变</td><td>0</td><td>false</td><td>幂等无变更</td></tr>
     * </table>
     * 注意第三档：字段值恰好相同也会让 affectedRows = 0，语义上正是「无事发生」，
     * 同样返回 false，无需特判。
     *
     * <p><b>SET 里刻意不写 {@code update_time = NOW()}</b>：那会让每次调用都「有变更」，
     * affectedRows 恒为 2，于是重复 grant 也返回 {@code granted=true}（N21 语义要求 false）。
     * 这个坑 mock 单测看不出来，必须真库调用两次才能发现。
     *
     * @param userId      用户ID
     * @param courseId    课程ID
     * @param source      来源：{@code order} / {@code free} / {@code grant}
     * @param orderId     来源订单ID（仅 source=order 时非空）
     * @param grantReason 授予说明（仅 source=grant 时非空）
     * @return {@code affectedRows > 0}：true = 新插入或复活，false = 本来就有有效学习权
     */
    @Insert("INSERT INTO `user_course` "
            + "(`user_id`, `course_id`, `source`, `order_id`, `grant_reason`, `deleted`) "
            + "VALUES (#{userId}, #{courseId}, #{source}, #{orderId}, #{grantReason}, 0) AS new "
            + "ON DUPLICATE KEY UPDATE "
            + "`source`       = IF(`user_course`.`deleted` = 1, new.`source`,       `user_course`.`source`), "
            + "`order_id`     = IF(`user_course`.`deleted` = 1, new.`order_id`,     `user_course`.`order_id`), "
            + "`grant_reason` = IF(`user_course`.`deleted` = 1, new.`grant_reason`, `user_course`.`grant_reason`), "
            + "`deleted`      = 0")
    int grantEnroll(@Param("userId") Long userId,
                    @Param("courseId") Long courseId,
                    @Param("source") String source,
                    @Param("orderId") Long orderId,
                    @Param("grantReason") String grantReason);
}
