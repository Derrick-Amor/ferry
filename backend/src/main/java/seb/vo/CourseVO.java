package seb.vo;

import lombok.Data;
import seb.entity.Course;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 课程对外视图。
 *
 * <p>字段与 {@link Course} 一一对应、顺序一致，JSON 形状不变——这次只换类型不动契约。
 * 以后课程表要加内部字段（审核流水、封面原图地址之类），加在实体上、不加在这里，
 * 接口就不会被动变大。
 */
@Data
public class CourseVO {

    private Long id;

    private String courseName;

    /** 1.理论 2.实训 3.认证 */
    private Integer courseType;

    private String techSystem;

    private String techDirection;

    private String courseLevel;

    private Integer isFree;

    private BigDecimal price;

    private Long teacherId;

    private String teacherName;

    private String coverImage;

    private String description;

    private BigDecimal rating;

    private Integer enrollCount;

    private LocalDateTime listTime;

    /** 0.待审核 1.已上架 2.已下架 3.驳回 */
    private Integer status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * 实体转视图。
     *
     * @param course 实体；为 null 时返回 null
     * @return 视图对象
     */
    public static CourseVO of(Course course) {
        if (course == null) {
            return null;
        }
        CourseVO vo = new CourseVO();
        vo.setId(course.getId());
        vo.setCourseName(course.getCourseName());
        vo.setCourseType(course.getCourseType());
        vo.setTechSystem(course.getTechSystem());
        vo.setTechDirection(course.getTechDirection());
        vo.setCourseLevel(course.getCourseLevel());
        vo.setIsFree(course.getIsFree());
        vo.setPrice(course.getPrice());
        vo.setTeacherId(course.getTeacherId());
        vo.setTeacherName(course.getTeacherName());
        vo.setCoverImage(course.getCoverImage());
        vo.setDescription(course.getDescription());
        vo.setRating(course.getRating());
        vo.setEnrollCount(course.getEnrollCount());
        vo.setListTime(course.getListTime());
        vo.setStatus(course.getStatus());
        vo.setCreateTime(course.getCreateTime());
        vo.setUpdateTime(course.getUpdateTime());
        return vo;
    }
}
