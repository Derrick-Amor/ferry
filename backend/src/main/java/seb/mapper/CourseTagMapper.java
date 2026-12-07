package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import seb.entity.CourseTag;

/** 课程标签的数据访问；筛选与回显都走 {@code tag_type + tag_value} 索引。 */
public interface CourseTagMapper extends BaseMapper<CourseTag> {
}
