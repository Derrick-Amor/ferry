package seb.service;

import seb.common.PageResult;
import seb.dto.ReviewDTO;
import seb.vo.ReviewVO;

/** 课程评价（S-1）：一人一课一条，可改不可增。 */
public interface ReviewService {

    /**
     * 提交/修改评价。
     *
     * <p>门槛是「有学习权」（{@code canStudy}，等价 {@code purchased}），**不是**
     * 「真的买过」（{@code enrolled}）：免费课学员开通后同样能评，他们是最早的真实反馈来源。
     *
     * @param userId   评价人（必须是学员）
     * @param courseId 课程ID
     * @param dto      评分 / 评论 / 匿名
     */
    void submit(Long userId, Long courseId, ReviewDTO dto);

    /** 某门课的评价列表（最新的在前）。 */
    PageResult<ReviewVO> list(Long courseId, long page, long size);
}
