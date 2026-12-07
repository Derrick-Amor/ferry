package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.common.cache.ListCache;
import seb.dto.ReviewDTO;
import seb.entity.Course;
import seb.entity.CourseReview;
import seb.entity.User;
import seb.mapper.CourseMapper;
import seb.mapper.CourseReviewMapper;
import seb.mapper.UserMapper;
import seb.service.EnrollmentService;
import seb.service.ReviewService;
import seb.vo.ReviewVO;

import jakarta.annotation.Resource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ReviewServiceImpl implements ReviewService {

    @Resource private CourseReviewMapper reviewMapper;
    @Resource private CourseMapper courseMapper;
    @Resource private UserMapper userMapper;
    @Resource private EnrollmentService enrollmentService;
    @Resource private ListCache listCache;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submit(Long userId, Long courseId, ReviewDTO dto) {
        if (userId == null) throw new BusinessException("未登录");
        Course course = courseMapper.selectById(courseId);
        if (course == null) throw new BusinessException("课程不存在");

        User user = userMapper.selectById(userId);
        // 学员和讲师都能评价（教师也可像学生一样买课/学习，见产品决定），
        // 但讲师不能评价自己发布的课——否则「自评五星」会把评分体系变成摆设。
        if (user == null || user.getRole() == null || (user.getRole() != 0 && user.getRole() != 1)) {
            throw new BusinessException(403, "仅学员和讲师可提交课程评价");
        }
        if (user.getRole() == 1 && course.getTeacherId() != null && course.getTeacherId().equals(userId)) {
            throw new BusinessException("不能评价自己发布的课程");
        }
        // 门槛是「有学习权」而不是「付过钱」：免费课学员 purchased=true / enrolled=false，
        // 用 enrolled 判会把最有反馈意愿的人挡在门外（PRD §5.5）。
        if (!enrollmentService.canStudy(userId, course)) {
            throw new BusinessException("请先获得该课程的学习权再评价");
        }

        CourseReview exist = reviewMapper.selectOne(new LambdaQueryWrapper<CourseReview>()
                .eq(CourseReview::getUserId, userId)
                .eq(CourseReview::getCourseId, courseId));
        int anonymous = dto.getAnonymous() != null ? dto.getAnonymous() : 0;
        String content = StrUtil.isBlank(dto.getContent()) ? null : dto.getContent().trim();
        if (exist == null) {
            CourseReview review = new CourseReview();
            review.setUserId(userId);
            review.setCourseId(courseId);
            review.setScore(dto.getScore());
            review.setContent(content);
            review.setAnonymous(anonymous);
            review.setDeleted(0);
            reviewMapper.insert(review);
        } else {
            // 一人一课一条：重复提交是「改评价」，不是「再评一次」。
            // 走 UPDATE 而不是 INSERT，避免撞 uk_course_review_user_course。
            exist.setScore(dto.getScore());
            exist.setContent(content);
            exist.setAnonymous(anonymous);
            reviewMapper.updateById(exist);
        }

        // 聚合写回 course.rating / review_count；先写库再失效列表缓存，
        // 否则列表页会拿着旧评分挂 60 秒。
        reviewMapper.refreshCourseAggregate(courseId);
        listCache.invalidate("course");
    }

    @Override
    public PageResult<ReviewVO> list(Long courseId, long page, long size) {
        Course course = courseMapper.selectById(courseId);
        if (course == null) throw new BusinessException("课程不存在");
        Page<CourseReview> p = reviewMapper.selectPage(new Page<>(page, size),
                new LambdaQueryWrapper<CourseReview>()
                        .eq(CourseReview::getCourseId, courseId)
                        .eq(CourseReview::getDeleted, 0)
                        .orderByDesc(CourseReview::getCreateTime)
                        .orderByDesc(CourseReview::getId));
        List<CourseReview> rows = p.getRecords();
        Map<Long, String> nicknames = nicknamesOf(rows);
        List<ReviewVO> list = rows.stream()
                .map(r -> ReviewVO.of(r, nicknames.get(r.getUserId())))
                .toList();
        return new PageResult<>(list, p.getTotal());
    }

    /** 一次查出本页所有评价人昵称，避免每条评价再查一次用户表。 */
    private Map<Long, String> nicknamesOf(List<CourseReview> rows) {
        if (rows == null || rows.isEmpty()) return Map.of();
        Set<Long> userIds = rows.stream().map(CourseReview::getUserId).collect(Collectors.toSet());
        List<User> users = userMapper.selectBatchIds(userIds);
        Map<Long, String> map = new HashMap<>();
        if (users != null) {
            for (User u : users) {
                map.put(u.getId(), StrUtil.isNotBlank(u.getNickname()) ? u.getNickname() : u.getUsername());
            }
        }
        return map;
    }
}
