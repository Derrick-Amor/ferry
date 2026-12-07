package seb.service;

import seb.entity.CourseTag;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 课程标签：技术体系 / 技术方向的多值读写。 */
public interface TagService {

    /**
     * 替换式写入一门课的标签：先删后插，保证「取消勾选」也能生效。
     *
     * @param courseId   课程ID
     * @param systems    技术体系（≥1，调用方已校验）
     * @param directions 技术方向（0~3，调用方已校验）
     */
    void replaceTags(Long courseId, List<String> systems, List<String> directions);

    /** 一门课的标签，按 sort_no 升序。 */
    List<CourseTag> listByCourse(Long courseId);

    /**
     * 批量取多门课的标签（列表页一次查询，避免 N+1）。
     *
     * @param courseIds 课程ID集合
     * @return courseId → 标签列表
     */
    Map<Long, List<CourseTag>> groupByCourses(Collection<Long> courseIds);
}
