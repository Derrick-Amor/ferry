package seb.service.impl;

import cn.hutool.core.util.IdUtil;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import seb.common.BusinessException;
import seb.common.ImageTypeSniffer;
import seb.service.UploadService;
import seb.vo.UploadVO;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;

@Service
public class UploadServiceImpl implements UploadService {

    /** 封面目录：命名卷内的新子目录，不能写 cover/（宿主机只读挂载） */
    private static final String COVER_DIR = "uploads/course-cover";
    /** 视频目录：同上，不能写 video/ */
    private static final String VIDEO_DIR = "uploads/lesson-video";
    /** 图文章节内嵌图片 */
    private static final String CHAPTER_IMAGE_DIR = "uploads/chapter-image";
    /** 章节附件（PDF/Office/ZIP/文本） */
    private static final String CHAPTER_FILE_DIR = "uploads/chapter-file";

    private static final long COVER_MAX_BYTES = 2L * 1024 * 1024;
    private static final long VIDEO_MAX_BYTES = 200L * 1024 * 1024;
    private static final long CHAPTER_IMAGE_MAX_BYTES = 5L * 1024 * 1024;
    private static final long CHAPTER_FILE_MAX_BYTES = 20L * 1024 * 1024;

    /** 附件扩展名白名单，与 CourseServiceImpl#requireAllowedFile 保持一致 */
    private static final Set<String> FILE_EXTS = Set.of(
            ".pdf", ".doc", ".docx", ".ppt", ".pptx", ".xls", ".xlsx", ".zip", ".txt", ".md");

    @Override
    public UploadVO uploadCover(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException("请选择要上传的图片");
        if (file.getSize() > COVER_MAX_BYTES) throw new BusinessException("封面图片不能超过 2MB");
        String ext = ImageTypeSniffer.resolve(file);
        if (ext == null) throw new BusinessException("封面仅支持 JPG、PNG、WebP、GIF 格式");
        String url = store(file, COVER_DIR, ext);
        return new UploadVO(url, file.getSize());
    }

    @Override
    public UploadVO uploadVideo(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException("请选择要上传的视频");
        if (file.getSize() > VIDEO_MAX_BYTES) throw new BusinessException("视频文件不能超过 200MB");
        String ext = resolveVideoExt(file);
        if (ext == null) throw new BusinessException("视频仅支持 MP4、WebM、OGG 格式");
        String url = store(file, VIDEO_DIR, ext);
        return new UploadVO(url, file.getSize());
    }

    @Override
    public UploadVO uploadChapterImage(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException("请选择要上传的图片");
        if (file.getSize() > CHAPTER_IMAGE_MAX_BYTES) throw new BusinessException("章节图片不能超过 5MB");
        String ext = ImageTypeSniffer.resolve(file);
        if (ext == null) throw new BusinessException("图片仅支持 JPG、PNG、WebP、GIF 格式");
        String url = store(file, CHAPTER_IMAGE_DIR, ext);
        return new UploadVO(url, file.getSize(), originalName(file, "章节图片"));
    }

    @Override
    public UploadVO uploadChapterFile(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException("请选择要上传的附件");
        if (file.getSize() > CHAPTER_FILE_MAX_BYTES) throw new BusinessException("附件不能超过 20MB");
        String ext = resolveFileExt(file);
        if (ext == null) throw new BusinessException("附件仅支持 PDF、Word、PPT、Excel、ZIP、TXT、MD 格式");
        String url = store(file, CHAPTER_FILE_DIR, ext);
        return new UploadVO(url, file.getSize(), originalName(file, "章节附件"));
    }

    /** 落盘并返回可访问 URL；文件名由服务端生成，不采信原始文件名。 */
    private String store(MultipartFile file, String dirPath, String ext) {
        File dir = new File(dirPath);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new BusinessException(500, "上传目录创建失败");
        }
        String storedName = IdUtil.fastSimpleUUID() + ext;
        File dest = new File(dir, storedName);
        try {
            file.transferTo(dest.getAbsoluteFile());
        } catch (IOException e) {
            throw new BusinessException(500, "文件保存失败");
        }
        return "/" + dirPath + "/" + storedName;
    }

    /** 原始文件名：去掉路径与控制字符，仅用于展示；落盘名始终是 UUID。 */
    private String originalName(MultipartFile file, String fallback) {
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) return fallback;
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) return fallback;
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    /**
     * 视频类型判定：以文件头为准。
     *
     * <p>不信扩展名：把 exe 改名成 mp4 再配上 video/mp4 的 Content-Type 是最常见的绕过方式。
     * MP4 的 {@code ftyp} 在 offset 4；WebM 是 EBML 头；OGG 是 {@code OggS}。
     *
     * @param file 上传文件
     * @return 后缀；不是可接受的视频时返回 null
     */
    private String resolveVideoExt(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            byte[] head = in.readNBytes(12);
            if (head.length >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
                return ".mp4";
            }
            if (head.length >= 4 && (head[0] & 0xFF) == 0x1A && (head[1] & 0xFF) == 0x45
                    && (head[2] & 0xFF) == 0xDF && (head[3] & 0xFF) == 0xA3) {
                return ".webm";
            }
            if (head.length >= 4 && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') {
                return ".ogg";
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 附件类型判定：扩展名白名单 + 文件头一致性。
     *
     * <p>PDF / ZIP / 旧版 Office 三类文件头很容易识别，识别出来必须与扩展名归为一类；
     * txt/md 没有魔数，只做扩展名白名单。
     *
     * @param file 上传文件
     * @return 后缀；不是可接受的附件时返回 null
     */
    private String resolveFileExt(MultipartFile file) {
        String ext = extensionOf(file.getOriginalFilename());
        if (ext == null || !FILE_EXTS.contains(ext)) return null;
        String expected = familyOf(ext);
        // 纯文本没有可用的魔数：按扩展名放行，避免「Markdown 恰好以 PK 开头」被误杀
        if ("text".equals(expected)) return ext;
        try (InputStream in = file.getInputStream()) {
            byte[] head = in.readNBytes(8);
            String actual = magicFamily(head);
            // 认得出文件头时必须与扩展名同族；认不出（空文件）就交给扩展名白名单
            if (actual != null && !actual.equals(expected)) return null;
        } catch (IOException e) {
            return null;
        }
        return ext;
    }

    private String extensionOf(String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return null;
        return name.substring(dot).toLowerCase(Locale.ROOT);
    }

    /** 扩展名归族：pdf / zip（docx/xlsx/pptx 都是 zip）/ ole（doc/xls/ppt）/ text */
    private String familyOf(String ext) {
        return switch (ext) {
            case ".pdf" -> "pdf";
            case ".docx", ".xlsx", ".pptx", ".zip" -> "zip";
            case ".doc", ".xls", ".ppt" -> "ole";
            default -> "text";
        };
    }

    private String magicFamily(byte[] head) {
        if (head == null || head.length < 4) return null;
        if (head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F') return "pdf";
        if (head[0] == 'P' && head[1] == 'K') return "zip";
        if ((head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
                && (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0) return "ole";
        return null;
    }
}
