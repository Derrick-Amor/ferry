package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import seb.entity.Course;

/**
 * {@code course} 的数据访问。
 *
 * <p>除了 MyBatis-Plus 的通用 CRUD，这里只有两个「重算报名人数」的语句，
 * 它们带着一条铁律：<b>{@code enroll_count} 只允许由重算写入，禁止任何 {@code +1 / -1}</b>。
 * 详见下面两个方法各自的说明。
 *
 * <p>{@code @MapperScan("seb.mapper")} 已全局扫描，不需要 {@code @Mapper} 注解。
 */
public interface CourseMapper extends BaseMapper<Course> {

    /**
     * 重算单门课程的报名人数。
     *
     * <p><b>这是唯一允许写 {@code course.enroll_count} 的入口，禁止任何 {@code +1 / -1}。</b>
     * 计数器式的加减有三个改不掉的毛病：① 用户退课/退款时减不到（没有对应事件）；
     * ② 迁移回填、管理员授予、免费课开通这些「非订单」路径必漏一处；
     * ③ 一旦漏过一次，误差永久累积，只能靠人肉对账。改成「数一遍写下来」，
     * 跑一百次结果相同，任何时刻都能自愈（A-S2-1 / A-S2-5）。
     *
     * <p>用 {@code LEFT JOIN} 而不是 {@code INNER JOIN}：一门还没有人获得学习权的课程
     * 必须在聚合结果里落 0。写成内连接的话，这类课程压根不会出现在结果集里，
     * 种子里手填的 842 / 1286 这类假数字就会永远留在库中——那正是 S-2 要修的东西。
     *
     * @param courseId 课程ID
     * @return 影响行数（课程不存在时为 0）
     */
    @Update("UPDATE `course` c "
            + "LEFT JOIN ("
            + "  SELECT `course_id`, COUNT(*) AS `cnt` FROM `user_course` "
            + "  WHERE `deleted` = 0 GROUP BY `course_id`"
            + ") t ON t.`course_id` = c.`id` "
            + "SET c.`enroll_count` = COALESCE(t.`cnt`, 0) "
            + "WHERE c.`id` = #{courseId}")
    int recountEnrollCount(@Param("courseId") Long courseId);

    /**
     * 全库重算报名人数（A-S2-5 的运维入口，也是 V4 迁移最后一段做的事）。
     *
     * <p><b>这是唯一允许写 {@code course.enroll_count} 的入口，禁止任何 {@code +1 / -1}</b>，
     * 理由同 {@link #recountEnrollCount}。
     *
     * <p>刻意不带 {@code WHERE}：全量扫一遍的代价是「一次聚合 + 一次全表更新」，
     * 在课程量级（几十~几千）上远小于维护一套增量一致性的复杂度；
     * 而且它天然幂等，出了任何数据事故都可以先跑一遍再排查。
     *
     * @return 被更新的行数（即课程总数）
     */
    @Update("UPDATE `course` c "
            + "LEFT JOIN ("
            + "  SELECT `course_id`, COUNT(*) AS `cnt` FROM `user_course` "
            + "  WHERE `deleted` = 0 GROUP BY `course_id`"
            + ") t ON t.`course_id` = c.`id` "
            + "SET c.`enroll_count` = COALESCE(t.`cnt`, 0)")
    int recountAllEnrollCount();

    /**
     * 只取「待审核修改快照」这一列（V8）。
     *
     * <p>为什么单独查：{@code pending_payload} 是 mediumtext，可能包含整门课的图文正文，
     * 列表 / 详情查询完全用不到它。实体上标了 {@code @TableField(select = false)}，
     * 只有编辑审核这条链路才显式取一次。
     *
     * @param courseId 课程ID
     * @return JSON 字符串；没有待审修改时为 null
     */
    @Select("SELECT `pending_payload` FROM `course` WHERE `id` = #{courseId}")
    String selectPendingPayload(@Param("courseId") Long courseId);
}
