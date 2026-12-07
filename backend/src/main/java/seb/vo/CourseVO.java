package seb.vo;

import lombok.Data;
import seb.entity.Course;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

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

    /** 评价条数（V5 起由评价表聚合；无评价为 0） */
    private Integer reviewCount;

    /**
     * 技术体系多选（B3 起由 course_tag 承载）。
     *
     * <p>旧的 {@code techSystem} 单值字段仍保留（双写 + 只读），前端新代码读这两个列表。
     */
    private List<String> techSystems;

    /** 技术方向多选（0~3 个）。 */
    private List<String> techDirections;

    private Integer enrollCount;

    private LocalDateTime listTime;

    /** 0.待审核 1.已上架 2.已下架 3.驳回 */
    private Integer status;

    /**
     * 是否已停开（软删）。
     *
     * <p>V1~V3 的 {@code course} 表没有软删列（V5 才加），所以 B1 阶段恒为 false。
     * 先把它放进 VO 是因为前端「我的课程」已经要按它分支（{@code status≠1 || deleted}
     * 时禁用入口），字段先立住，V5 之后只改赋值来源，不用再动契约。
     */
    private Boolean deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /** 是否有待审核的内容修改（仅「我发布的课程」需要展示，V8） */
    private Boolean pendingUpdate;

    /**
     * 当前用户能否学习（免费课或已购）。
     *
     * <p>匿名访问时为 false。注意：列表接口是**带缓存**的，所以这个字段绝不能
     * 跟着缓存的 VO 一起存进去（会把 A 的购买状态发给 B）；缓存里恒为 null，
     * 由 Service 在取到缓存后按当前用户补填，见 {@code CourseServiceImpl.fillOwnership}。
     */
    private Boolean purchased;

    /**
     * 当前用户是否真的拥有学习权（{@code user_course} 有行且 {@code deleted=0}）。
     *
     * <p>与 {@link #purchased} 的区别（架构文档 §10，别合并）：
     * {@code purchased} = 免费课 || {@code enrolled}，前端拿它决定「继续学习 / 立即购买」；
     * {@code enrolled} 只表示「有没有那行学习权记录」，用于「我的课程」标注来源与可观测性。
     * 免费课首访前 {@code purchased=true} 但 {@code enrolled=false}——拿 {@code enrolled}
     * 当按钮条件，免费课会被判成未购。
     *
     * <p>与 {@code purchased} 一样，**不进列表缓存**（用户相关）。
     */
    private Boolean enrolled;

    /**
     * 实体转视图。
     *
     * @param course 实体；为 null 时返回 null
     * @return 视图对象，{@code purchased} 为 null（由调用方按用户决定）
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
        vo.setReviewCount(course.getReviewCount() != null ? course.getReviewCount() : 0);
        vo.setEnrollCount(course.getEnrollCount());
        vo.setListTime(course.getListTime());
        vo.setStatus(course.getStatus());
        // V4 起 course 有真实软删列；改动前这里写死 FALSE（当时库里还没这列）。
        // 列表缓存的是这一份「与用户无关」的快照，deleted 属于行数据，进缓存没问题。
        vo.setDeleted(course.getDeleted() != null && course.getDeleted() == 1);
        vo.setCreateTime(course.getCreateTime());
        vo.setUpdateTime(course.getUpdateTime());
        // 课程自身数据，与用户无关，可以随列表缓存一起走
        vo.setPendingUpdate(course.getPendingApplyId() != null);
        return vo;
    }

    /**
     * 实体转视图，并带上「当前用户是否能学」。
     *
     * <p>为什么不在 {@link #of(Course)} 里读 {@code UserContext}：静态工厂被 6 处调用，
     * 有的在缓存写入路径上（那时还不知道是谁在请求）、有的在后台任务里（根本没有用户）。
     * 让工厂偷偷读线程上下文是典型的隐式依赖，会出现「同样的调用有时带 purchased、
     * 有时不带」这种最难查的差异。
     *
     * @param course    实体；为 null 时返回 null
     * @param purchased 当前用户能否学习
     * @return 视图对象
     */
    public static CourseVO of(Course course, Boolean purchased) {
        CourseVO vo = of(course);
        if (vo != null) {
            vo.setPurchased(purchased);
        }
        return vo;
    }
}
