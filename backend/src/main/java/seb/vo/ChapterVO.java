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

    /** 1视频 2图文 3图片 4附件；老数据没有该列值时按「有 videoUrl 即视频」兜底 */
    private Integer contentType;

    private String videoUrl;

    /** 图文正文（Markdown）；只在学习接口返回，详情接口会清空 */
    private String content;

    /** 图片/附件地址；只在学习接口返回，详情接口会清空 */
    private String fileUrl;

    private String fileName;

    private Long fileSize;

    private Integer duration;

    private Integer sortNo;

    /**
     * 当前用户是否已完成本章。
     *
     * <p>口径（PRD §5.2）：有视频的章节看「历史最大播放位置 / 时长 >= 90%」，
     * 无视频章节由学员手动标记。未登录 / 没学习权时恒 {@code false}
     * （不是 null——前端不必再判一次「这个字段有没有」）。
     */
    private Boolean completed;

    /**
     * 当前用户在本章的历史最大播放位置（秒），用于「继续播放」定位与进度条。
     *
     * <p>历史最大、不是当前位置：学员拖回前面重看时这个数不会变小。
     * 没有记录时为 0。
     */
    private Integer maxPosition;

    public static ChapterVO of(CourseChapter c) {
        if (c == null) {
            return null;
        }
        ChapterVO vo = new ChapterVO();
        vo.setId(c.getId());
        vo.setCourseId(c.getCourseId());
        vo.setChapterName(c.getChapterName());
        vo.setContentType(resolveType(c));
        vo.setVideoUrl(c.getVideoUrl());
        vo.setContent(c.getContent());
        vo.setFileUrl(c.getFileUrl());
        vo.setFileName(c.getFileName());
        vo.setFileSize(c.getFileSize());
        vo.setDuration(c.getDuration());
        vo.setSortNo(c.getSortNo());
        // 默认值：不带学习进度时也要给出「未完成 / 没播过」，让前端少一层判空
        vo.setCompleted(Boolean.FALSE);
        vo.setMaxPosition(0);
        return vo;
    }

    /** 老数据没有 content_type 时按视频地址推断，避免升级后历史章节全部变成空文章 */
    public static int resolveType(CourseChapter c) {
        if (c.getContentType() != null) return c.getContentType();
        return c.getVideoUrl() == null || c.getVideoUrl().isBlank() ? 2 : 1;
    }
}
