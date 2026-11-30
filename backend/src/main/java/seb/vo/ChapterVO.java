package seb.vo;

import lombok.Data;
import seb.entity.CourseChapter;

/**
 * 课程章节视图。
 *
 * <p>{@code videoUrl} 目前对所有能看详情的人开放——包括没买课的。这在业务上
 * 是否合适另说（试看？），但这次只做类型收敛，不改变可见性。
 */
@Data
public class ChapterVO {

    private Long id;

    private Long courseId;

    private String chapterName;

    private String videoUrl;

    private Integer duration;

    private Integer sortNo;

    public static ChapterVO of(CourseChapter c) {
        if (c == null) {
            return null;
        }
        ChapterVO vo = new ChapterVO();
        vo.setId(c.getId());
        vo.setCourseId(c.getCourseId());
        vo.setChapterName(c.getChapterName());
        vo.setVideoUrl(c.getVideoUrl());
        vo.setDuration(c.getDuration());
        vo.setSortNo(c.getSortNo());
        return vo;
    }
}
