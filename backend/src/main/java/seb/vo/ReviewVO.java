package seb.vo;

import lombok.Data;
import seb.entity.CourseReview;

import java.time.LocalDateTime;

/**
 * 课程评价对外视图。
 *
 * <p>匿名评价的 {@code nickname} 统一显示「匿名学员」，但 {@code score} 照常参与聚合——
 * 匿名的目的是保护表达，不是让评价失效（PRD §5.5）。
 */
@Data
public class ReviewVO {

    private Long id;
    private Integer score;
    private String content;
    private Boolean anonymous;
    private String nickname;
    private LocalDateTime createTime;

    /**
     * @param review   评价实体
     * @param nickname 评价人昵称；匿名时由本方法覆盖为「匿名学员」
     * @return 视图对象
     */
    public static ReviewVO of(CourseReview review, String nickname) {
        if (review == null) return null;
        ReviewVO vo = new ReviewVO();
        vo.setId(review.getId());
        vo.setScore(review.getScore());
        vo.setContent(review.getContent());
        boolean anonymous = review.getAnonymous() != null && review.getAnonymous() == 1;
        vo.setAnonymous(anonymous);
        vo.setNickname(anonymous ? "匿名学员" : (nickname == null || nickname.isBlank() ? "学员" : nickname));
        vo.setCreateTime(review.getCreateTime());
        return vo;
    }
}
