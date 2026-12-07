package seb.service;

import org.springframework.web.multipart.MultipartFile;
import seb.vo.UploadVO;

/**
 * 课程素材上传（封面 / 视频）。
 *
 * <p>落盘位置必须是命名卷里的<b>新</b>子目录：{@code /app/uploads} 是命名卷（可写），
 * 但 {@code video/cover/logo/demo} 四个子目录是宿主机 {@code :ro} 只读挂载，
 * 往里写必然 500。所以封面用 {@code course-cover}、视频用 {@code lesson-video}。
 */
public interface UploadService {

    /** 上传封面（≤2MB，JPG/PNG/WebP/GIF）。 */
    UploadVO uploadCover(MultipartFile file);

    /** 上传视频（≤200MB，MP4/WebM/OGG）；容器内无 ffmpeg，时长由前端读取后随表单提交。 */
    UploadVO uploadVideo(MultipartFile file);

    /** 上传课程正文里的图片（≤5MB，JPG/PNG/WebP/GIF）。 */
    UploadVO uploadChapterImage(MultipartFile file);

    /** 上传章节附件（≤20MB，PDF/Word/PPT/Excel/ZIP/TXT/MD）。 */
    UploadVO uploadChapterFile(MultipartFile file);
}
