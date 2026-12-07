package seb.vo;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 简历上传结果。
 *
 * <p>只有三个字段，看着不值得单独建类；但上传接口原来返回 Map，
 * 前端拿到的是「什么都有可能是任何类型」的对象。定成 VO 之后，
 * resumeId 是数字、fileName 是字符串这件事由编译期保证。
 */
@Data
@AllArgsConstructor
public class ResumeUploadVO {

    private Long resumeId;

    private String fileName;

    private String url;
}
