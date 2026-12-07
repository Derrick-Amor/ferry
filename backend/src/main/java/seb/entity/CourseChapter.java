package seb.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
@TableName("course_chapter")
public class CourseChapter {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long courseId;
    private String chapterName;
    /** 1视频 2图文 3图片 4附件（V7） */
    private Integer contentType;
    private String videoUrl;
    /** 图文正文（Markdown） */
    private String content;
    /** 图片/附件地址 */
    private String fileUrl;
    /** 附件原始文件名 */
    private String fileName;
    /** 附件字节数 */
    private Long fileSize;
    private Integer duration;
    private Integer sortNo;
}
