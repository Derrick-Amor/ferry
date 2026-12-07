package seb.common;

import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;

/**
 * 图片类型嗅探：先看 Content-Type，再看文件头（magic bytes）。
 *
 * <p>只信 Content-Type 的话，一个改了后缀的任意文件也能存进来；只信文件头又会挡住
 * 某些客户端（它们统一发 {@code application/octet-stream}）。两者都过一遍，成本可以忽略。
 * 两者都有结论时必须一致，挡住「png 的字节 + jpeg 的声明」这类混淆。
 *
 * <p>头像（B1）与课程封面（B3）共用这一份实现，避免两处嗅探逻辑各自演化。
 */
public final class ImageTypeSniffer {

    private ImageTypeSniffer() {
    }

    /**
     * 由实际内容判断图片类型，返回落盘后缀。
     *
     * @param file 上传文件
     * @return {@code .jpg/.png/.webp/.gif}；不是可接受的图片时返回 null
     */
    public static String resolve(MultipartFile file) {
        if (file == null) return null;
        String contentType = file.getContentType();
        String byType = null;
        if (contentType != null) {
            byType = switch (contentType.toLowerCase().split(";")[0].trim()) {
                case "image/jpeg", "image/jpg" -> ".jpg";
                case "image/png" -> ".png";
                case "image/webp" -> ".webp";
                case "image/gif" -> ".gif";
                default -> null;
            };
        }
        try (InputStream in = file.getInputStream()) {
            byte[] head = in.readNBytes(12);
            String byMagic = sniff(head);
            if (byType != null && byMagic != null) return byType.equals(byMagic) ? byType : null;
            return byMagic != null ? byMagic : byType;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 按文件头识别图片格式。
     *
     * @param head 文件前若干字节
     * @return 后缀；识别不出返回 null
     */
    public static String sniff(byte[] head) {
        if (head == null || head.length < 4) return null;
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) return ".jpg";
        if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return ".png";
        if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F') return ".gif";
        if (head.length >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') return ".webp";
        return null;
    }
}
