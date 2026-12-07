package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import seb.entity.CourseReview;

/**
 * 课程评价的数据访问。
 *
 * <p>除了继承 {@link BaseMapper}，只有一个聚合写回方法：评价新增/修改后，
 * 把 {@code course.rating} 与 {@code review_count} 重算成真实值。
 *
 * <p><b>为什么聚合必须一条 SQL 做完</b>：如果先查 AVG 再 UPDATE，两条语句之间
 * 有另一个评价提交，写回去的就是旧平均数。这里用 {@code UPDATE ... LEFT JOIN}
 * 让读取与写入在同一条语句里完成；{@code LEFT JOIN} 而不是内连接，是为了让
 * 「最后一条评价被隐藏」的课程能落回 {@code rating=NULL}、{@code review_count=0}。
 */
public interface CourseReviewMapper extends BaseMapper<CourseReview> {

    /**
     * 按评价明细重算课程评分与评价数。
     *
     * @param courseId 课程ID
     * @return 受影响行数（课程存在时为 1）
     */
    @Update("UPDATE `course` c "
            + "LEFT JOIN ("
            + "  SELECT `course_id`, ROUND(AVG(`score`), 1) AS `avg_score`, COUNT(*) AS `cnt`"
            + "  FROM `course_review` WHERE `course_id` = #{courseId} AND `deleted` = 0"
            + "  GROUP BY `course_id`"
            + ") r ON r.`course_id` = c.`id` "
            + "SET c.`rating` = r.`avg_score`, c.`review_count` = COALESCE(r.`cnt`, 0) "
            + "WHERE c.`id` = #{courseId}")
    int refreshCourseAggregate(@Param("courseId") Long courseId);
}
