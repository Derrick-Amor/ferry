package seb.service;

import seb.vo.JobApplicantVO;
import seb.vo.JobApplicationVO;
import seb.common.PageResult;
import seb.dto.JobApplyDTO;
import seb.dto.JobQuery;
import seb.entity.Job;
import seb.vo.JobVO;

import java.util.List;
import java.util.Map;

/**
 * 职位业务接口：浏览、收藏、投递与上下架申请。
 *
 * <p>S3 起 AI 面试整条链路迁到 {@code seb.interview}（{@code /api/interview/**}），
 * 本接口不再承载任何面试方法；投递侧也不再读 {@code ai_interview}
 * （练习与投递解耦，招聘方看不到练习分）。
 */
public interface JobService {

    /**
     * 分页查询已上架职位。
     *
     * @param query 查询条件
     * @return 分页结果
     */
    PageResult<JobVO> pageQuery(JobQuery query);

    /**
     * 职位详情。
     *
     * @param id     职位ID
     * @param userId 当前用户ID，可为 null（未登录）；用于回填「是否已收藏」
     * @return 职位视图
     */
    JobVO detail(Long id, Long userId);

    /**
     * 收藏 / 取消收藏（切换式）。
     *
     * @param userId 用户ID
     * @param jobId  职位ID
     */
    void collect(Long userId, Long jobId);

    /**
     * 投递职位并累加职位申请人数。
     *
     * @param userId   用户ID
     * @param jobId    职位ID
     * @param resumeId 简历ID，可为 null
     */
    void apply(Long userId, Long jobId, Long resumeId);

    /**
     * 企业申请上架职位：落库职位并生成一条待审核申请。
     *
     * @param userId 申请人（企业）ID
     * @param dto    职位信息
     */
    void applyList(Long userId, JobApplyDTO dto);

    /**
     * 查询当前用户（企业）发布的职位。
     *
     * @param userId 用户ID
     * @return 职位列表
     */
    List<JobVO> myJobs(Long userId);

    /**
     * 我收藏的岗位。
     *
     * @param userId 用户ID
     * @return 按收藏时间倒序；没有收藏时返回空列表
     */
    List<JobVO> myCollections(Long userId);

    /**
     * 查询某职位的候选人列表，含简历与面试结果。
     *
     * @param userId 当前用户（企业）ID
     * @param jobId  职位ID
     * @return 候选人信息列表
     */
    List<JobApplicantVO> myApplicants(Long userId, Long jobId);

    /**
     * 查询当前用户（学生）的全部投递记录。
     *
     * @param userId 用户ID
     * @return 投递记录列表
     */
    List<JobApplicationVO> myApplications(Long userId);

    /**
     * 企业更新候选人投递状态。
     *
     * @param userId  当前用户（企业）ID
     * @param applyId 投递记录ID
     * @param status  目标状态
     */
    void updateApplicantStatus(Long userId, Long applyId, Integer status);

    /**
     * 企业申请下架职位：仅生成一条待审核申请。
     *
     * @param userId 申请人ID
     * @param jobId  职位ID
     * @param reason 下架理由
     */
    void offline(Long userId, Long jobId, String reason);
}
