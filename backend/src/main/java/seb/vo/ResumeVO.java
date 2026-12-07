package seb.vo;

import lombok.Data;
import seb.entity.Resume;

import java.time.LocalDateTime;

/**
 * 简历对外视图。
 *
 * <p>简历是个人数据，接口返回什么字段应该由接口说了算，而不是由表结构说了算。
 * 现在只有 5 个字段，看起来「返回实体也没差」；但下一个版本如果要加
 * 解析结果、原文文本、向量 id 这类内部字段，实体直出就会把它们一起吐给前端。
 */
@Data
public class ResumeVO {

    private Long id;

    private Long userId;

    private String fileName;

    private String fileUrl;

    private LocalDateTime createTime;

    /**
     * 实体转视图。
     *
     * @param resume 实体；为 null 时返回 null
     * @return 视图对象
     */
    public static ResumeVO of(Resume resume) {
        if (resume == null) {
            return null;
        }
        ResumeVO vo = new ResumeVO();
        vo.setId(resume.getId());
        vo.setUserId(resume.getUserId());
        vo.setFileName(resume.getFileName());
        vo.setFileUrl(resume.getFileUrl());
        vo.setCreateTime(resume.getCreateTime());
        return vo;
    }
}
