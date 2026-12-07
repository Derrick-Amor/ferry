package seb.vo;

import lombok.Data;

/** 上传结果：可访问 URL + 文件字节数 + 原始文件名（图片/附件章节回显用）。 */
@Data
public class UploadVO {

    private String url;
    private Long size;
    /** 原始文件名；封面/视频等不需要展示文件名的场景为 null */
    private String name;

    /** 兼容旧调用：只有 URL 与大小 */
    public UploadVO(String url, Long size) {
        this(url, size, null);
    }

    public UploadVO(String url, Long size, String name) {
        this.url = url;
        this.size = size;
        this.name = name;
    }
}
