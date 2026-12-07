package seb.service;

import seb.vo.OrderDetailVO;
import seb.common.PageResult;
import seb.vo.CourseVO;
import seb.vo.JobVO;
import seb.vo.OrderVO;
import seb.vo.UserVO;

/**
 * 后台管理业务接口：用户、订单、课程、职位的管理与状态变更。
 */
public interface AdminService {

    /**
     * 分页查询用户，支持按用户名/昵称关键词、角色、状态筛选。
     *
     * @param keyword 用户名或昵称关键词
     * @param role    角色，null 表示全部
     * @param status  状态，null 表示全部
     * @param page    页码
     * @param size    每页条数
     * @return 用户脱敏信息的分页结果
     */
    PageResult<UserVO> userList(String keyword, Integer role, Integer status, long page, long size);

    /**
     * 启用 / 禁用用户。
     *
     * @param id     用户ID
     * @param status 0禁用 1正常
     */
    void userStatus(Long id, Integer status);

    /**
     * 分页查询订单。
     *
     * @param status  订单状态，null 表示全部
     * @param keyword 订单号关键词
     * @param page    页码
     * @param size    每页条数
     * @return 分页结果
     */
    PageResult<OrderVO> orderList(Integer status, String keyword, long page, long size);

    /**
     * 订单详情，含明细。
     *
     * @param id 订单ID
     * @return 含 {@code order} / {@code items} 的 Map
     */
    OrderDetailVO orderDetail(Long id);

    /**
     * 直接变更课程上下架状态（绕过审核流程）。
     *
     * <p>{@code status=2}（下架）必须带理由：写一条 {@code apply_type=3} 的申请流水，
     * 并给讲师发站内通知（PRD A-1）。校验顺序是「先查实体存在 → 再校验理由 → 再执行」，
     * 所以 {@code id=999999} 返回「课程不存在」而不是「下架必须填写理由」。
     *
     * @param id     课程ID
     * @param status 目标状态
     * @param reason 下架理由（status=2 时必填）
     */
    void courseStatus(Long id, Integer status, String reason);

    /**
     * 直接变更职位上下架状态（绕过审核流程），下架同样必须带理由。
     *
     * @param id     职位ID
     * @param status 目标状态
     * @param reason 下架理由（status=2 时必填）
     */
    void jobStatus(Long id, Integer status, String reason);

    /**
     * 管理员下架课程（带理由）：status=2 + 写申请流水 + 通知讲师。
     *
     * @param id     课程ID
     * @param reason 下架理由
     */
    void offlineCourse(Long id, String reason);

    /**
     * 管理员下架职位（带理由）：status=2 + 写申请流水 + 通知发布企业。
     *
     * @param id     职位ID
     * @param reason 下架理由
     */
    void offlineJob(Long id, String reason);

    /**
     * 软删课程：不物理删、不级联删章节；通知讲师，并给每个已购学员发「课程已停开」。
     *
     * @param id     课程ID
     * @param reason 删除理由
     */
    void softDeleteCourse(Long id, String reason);

    /**
     * 软删职位：已投递的学员仍能看到投递记录；通知发布者与投递过的学员。
     *
     * @param id     职位ID
     * @param reason 删除理由
     */
    void softDeleteJob(Long id, String reason);

    /** 恢复软删课程（幂等）。 */
    void restoreCourse(Long id);

    /** 恢复软删职位（幂等）。 */
    void restoreJob(Long id);

    /**
     * 重算报名人数（A-S2-5 的对账入口）。
     *
     * @param courseId 课程ID；null 表示全库
     * @return 被修正的课程数
     */
    int recountEnrollCount(Long courseId);

    /**
     * 管理员授予学习权（来源固定为 {@code grant}）。
     *
     * @param userId   用户ID
     * @param courseId 课程ID
     * @param reason   授予说明
     * @return true=本次获得（新增或复活）；false=本来就有
     */
    boolean grantEnroll(Long userId, Long courseId, String reason);

    /**
     * 分页查询课程（管理端可见已软删）。
     *
     * @param status  课程状态，null 表示全部
     * @param keyword 课程名称关键词
     * @param deleted 软删筛选：null=全部 / false=仅未删 / true=仅已删
     * @param page    页码
     * @param size    每页条数
     * @return 分页结果
     */
    PageResult<CourseVO> courseList(Integer status, String keyword, Boolean deleted, long page, long size);

    /**
     * 分页查询职位（管理端可见已软删）。
     *
     * @param status  职位状态，null 表示全部
     * @param keyword 岗位名称关键词
     * @param deleted 软删筛选：null=全部 / false=仅未删 / true=仅已删
     * @param page    页码
     * @param size    每页条数
     * @return 分页结果
     */
    PageResult<JobVO> jobList(Integer status, String keyword, Boolean deleted, long page, long size);
}
