package seb.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.entity.CourseTag;
import seb.mapper.CourseTagMapper;
import seb.service.TagService;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Service
public class TagServiceImpl implements TagService {

    @Resource private CourseTagMapper courseTagMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void replaceTags(Long courseId, List<String> systems, List<String> directions) {
        // 先删后插：编辑课程时用户可能取消勾选某个标签，只做 INSERT 会让旧标签永远留着。
        // 唯一键 (course_id, tag_type, tag_value) 是第二道防线，防的是并发下重复提交。
        courseTagMapper.delete(new LambdaQueryWrapper<CourseTag>()
                .eq(CourseTag::getCourseId, courseId));
        insertAll(courseId, CourseTag.TYPE_SYSTEM, systems);
        insertAll(courseId, CourseTag.TYPE_DIRECTION, directions);
    }

    @Override
    public List<CourseTag> listByCourse(Long courseId) {
        if (courseId == null) return List.of();
        return courseTagMapper.selectList(new LambdaQueryWrapper<CourseTag>()
                .eq(CourseTag::getCourseId, courseId)
                .orderByAsc(CourseTag::getTagType)
                .orderByAsc(CourseTag::getSortNo));
    }

    @Override
    public Map<Long, List<CourseTag>> groupByCourses(Collection<Long> courseIds) {
        if (courseIds == null || courseIds.isEmpty()) return Map.of();
        List<CourseTag> rows = courseTagMapper.selectList(new LambdaQueryWrapper<CourseTag>()
                .in(CourseTag::getCourseId, courseIds)
                .orderByAsc(CourseTag::getTagType)
                .orderByAsc(CourseTag::getSortNo));
        Map<Long, List<CourseTag>> grouped = new LinkedHashMap<>();
        if (rows == null) return grouped;
        for (CourseTag tag : rows) {
            grouped.computeIfAbsent(tag.getCourseId(), k -> new ArrayList<>()).add(tag);
        }
        return grouped;
    }

    private void insertAll(Long courseId, String type, List<String> values) {
        if (values == null || values.isEmpty()) return;
        // 去重按提交顺序保留第一个：用户勾选顺序就是展示顺序，重复值不能落两行
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String v : values) {
            if (StrUtil.isNotBlank(v)) unique.add(v.trim());
        }
        int sortNo = 1;
        for (String value : unique) {
            CourseTag tag = new CourseTag();
            tag.setCourseId(courseId);
            tag.setTagType(type);
            tag.setTagValue(value);
            tag.setSortNo(sortNo++);
            courseTagMapper.insert(tag);
        }
    }
}
