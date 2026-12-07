package seb.service;

import seb.vo.CourseDetailVO;
import seb.vo.CourseEditVO;
import seb.vo.CourseProgressVO;
import seb.vo.CourseStudyVO;
import seb.common.PageResult;
import seb.vo.CourseVO;
import seb.dto.CourseApplyDTO;
import seb.dto.CourseQuery;
import seb.dto.StudyProgressDTO;

import java.util.List;
import java.util.Map;

/**
 * 课程业务接口：浏览、收藏、学习进度与上下架申请。
 */
public interface CourseService {

    /**
     * 分页查询已上架课程，支持按类型、技术体系、方向、等级、免费与否筛选与排序。
     *
     * @param query 查询条件
     * @return 分页结果
     */
    PageResult<CourseVO> pageQuery(CourseQuery query);

    /**
     * 课程详情，含章节列表与当前用户是否已可学习。
     *
     * @param id 课程ID
     * @return 含 {@code course} / {@code chapters} / {@code purchased} 的 Map
     */
    CourseDetailVO detail(Long id);

    /**
     * 收藏 / 取消收藏（切换式）。
     *
     * @param userId   用户ID
     * @param courseId 课程ID
     */
    void collect(Long userId, Long courseId);

    /**
     * 进入学习页所需的课程、章节与进度信息。
     *
     * @param userId   用户ID
     * @param courseId 课程ID
     * @return 含 {@code course} / {@code chapters} / {@code progress} / {@code chapterId} 的 Map
     */
    CourseStudyVO study(Long userId, Long courseId);

    /**
     * 「我的学习进度」汇总（契约 N09）：进度、已完成/总章节数、学完时间与逐章状态。
     *
     * <p>没学习记录时返回完整空 VO（progress=0、chapters 空列表），不返回 null。
     * 没有学习权时抛「请先获得该课程的学习权」。
     *
     * @param userId   当前用户ID
     * @param courseId 课程ID
     * @return 进度汇总
     */
    CourseProgressVO courseProgress(Long userId, Long courseId);

    /**
     * 查询当前用户已购买的课程列表。
     *
     * @param userId 用户ID
     * @return 课程列表
     */
    List<CourseVO> myCourses(Long userId);

    /**
     * 查询当前用户（讲师 / 企业）自己发布的课程，四种状态全都要。
     *
     * <p>与 {@link #myCourses} 的区别：那是「我买的」，只含已上架课程；
     * 这是「我发布的」，必须把待审核（status=0）、已下架（2）、驳回（3）都带出来，
     * 否则申请人在审核通过前看不到自己刚提交的课程，会以为提交失败又提一遍。
     *
     * <p>按 {@code teacher_id} 过滤：该列由 {@link #applyList} 落库时写成申请人 userId，
     * V1 里有外键指向 {@code user.id}。不做角色校验——非讲师调用只会得到空列表，
     * 不存在越权读取他人数据的路径。
     *
     * @param userId 当前用户ID；为 null 时返回空列表
     * @return 课程列表，按创建时间倒序；没有发布过时返回空列表而不是 null / 异常
     */
    List<CourseVO> myPublished(Long userId);

    /**
     * 查询当前用户收藏的课程，按收藏时间倒序。
     *
     * <p>「我的收藏」是一个页面，课程与职位都要能出现。之前只有职位有列表接口，
     * 课程收藏点了按钮、库里也有记录，但页面上永远看不到——用户以为收藏没生效。
     *
     * @param userId 用户ID
     * @return 课程列表；没有收藏时返回空列表
     */
    List<CourseVO> myCollections(Long userId);

    /**
     * 上报学习进度（不存在则新建；免费课首次学习会累加报名人数）。
     *
     * @param userId 用户ID
     * @param dto    进度参数
     */
    void saveProgress(Long userId, StudyProgressDTO dto);

    /**
     * 讲师申请上架课程：落库课程与章节，并生成一条待审核申请。
     *
     * @param userId 申请人（讲师）ID
     * @param dto    课程信息与章节列表
     * @return 新建课程的 ID；发布成功的前端要拿它跳转，否则只能靠再查一遍列表猜是哪条
     */
    Long applyList(Long userId, CourseApplyDTO dto);

    /**
     * 讲师编辑自己课程时读取完整内容（含图文正文 / 附件地址）。
     *
     * @param userId   当前用户
     * @param courseId 课程ID
     * @return 课程、完整章节与是否有待审修改
     */
    CourseEditVO editDetail(Long userId, Long courseId);

    /**
     * 讲师提交课程内容修改申请（V8）。
     *
     * <p><b>不直接改线上内容</b>：把新内容序列化进 {@code course.pending_payload}，
     * 同时生成 / 复用一条 {@code apply_type=5} 的待审核申请。管理员通过后
     * 由 {@link #applyPendingChange(Long)} 落库，审核期间学员看到的仍是旧内容。
     *
     * @param userId   讲师ID
     * @param courseId 课程ID
     * @param dto      新内容
     * @return 申请ID
     */
    Long submitUpdate(Long userId, Long courseId, CourseApplyDTO dto);

    /**
     * 审核通过：把待审核快照写回课程、章节与标签，并清空 pending 标记。
     *
     * @param courseId 课程ID
     */
    void applyPendingChange(Long courseId);

    /**
     * 审核驳回 / 清理：只清空 pending 标记，线上内容保持不变。
     *
     * @param courseId 课程ID
     */
    void clearPendingChange(Long courseId);

    /**
     * 讲师申请下架课程：仅生成一条待审核申请，审核通过后才真正改状态。
     *
     * @param userId   申请人ID
     * @param courseId 课程ID
     * @param reason   下架理由
     */
    void offline(Long userId, Long courseId, String reason);
}
