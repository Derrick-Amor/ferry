package seb.controller;

import seb.auth.UserContext;
import seb.common.PageResult;
import seb.common.Result;
import seb.dto.ChapterCompleteDTO;
import seb.dto.ChapterProgressDTO;
import seb.dto.CourseApplyDTO;
import seb.dto.CourseQuery;
import seb.dto.ReviewDTO;
import seb.dto.StudyProgressDTO;
import seb.service.CourseService;
import seb.service.ProgressService;
import seb.service.ReviewService;
import seb.service.UploadService;
import seb.vo.ChapterProgressVO;
import seb.vo.CourseDetailVO;
import seb.vo.CourseEditVO;
import seb.vo.CourseProgressVO;
import seb.vo.CourseStudyVO;
import seb.vo.CourseVO;
import seb.vo.ReviewVO;
import seb.vo.UploadVO;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.annotation.Resource;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/course")
public class CourseController {

    @Resource
    private CourseService courseService;

    @Resource
    private ProgressService progressService;

    @Resource
    private ReviewService reviewService;

    @Resource
    private UploadService uploadService;

    @GetMapping("/list")
    public Result<PageResult<CourseVO>> list(CourseQuery query) {
        return Result.ok(courseService.pageQuery(query));
    }

    @GetMapping("/{id}")
    public Result<CourseDetailVO> detail(@PathVariable Long id) {
        return Result.ok(courseService.detail(id));
    }

    @PostMapping("/collect/{id}")
    public Result<Void> collect(@PathVariable Long id) {
        courseService.collect(UserContext.getUserId(), id);
        return Result.ok();
    }

    @GetMapping("/study/{id}")
    public Result<CourseStudyVO> study(@PathVariable Long id) {
        return Result.ok(courseService.study(UserContext.getUserId(), id));
    }

    @GetMapping("/mine")
    public Result<List<CourseVO>> mine() {
        return Result.ok(courseService.myCourses(UserContext.getUserId()));
    }

    /**
     * 讲师编辑课程：返回完整章节内容（含图文正文 / 附件地址）。
     *
     * <p>只有课程发布者本人能调用；公开详情接口不会返回这些字段。
     */
    @GetMapping("/edit/{id}")
    public Result<CourseEditVO> editDetail(@PathVariable Long id) {
        return Result.ok(courseService.editDetail(UserContext.getUserId(), id));
    }

    /**
     * 讲师提交课程内容修改（V8）：生成待审核申请，审核通过前线上仍是旧内容。
     */
    @PostMapping("/update/{id}")
    public Result<Long> submitUpdate(@PathVariable Long id, @Validated @RequestBody CourseApplyDTO dto) {
        return Result.ok(courseService.submitUpdate(UserContext.getUserId(), id, dto));
    }

    /**
     * 我收藏的课程。
     *
     * <p>路径是两段（/my/collections），不会和 {@code /{id}} 冲突；
     * 但别改成 {@code /myCollections}——那是单段，会被当成课程 ID。
     */
    @GetMapping("/my/collections")
    public Result<List<CourseVO>> myCollections() {
        return Result.ok(courseService.myCollections(UserContext.getUserId()));
    }

    /**
     * 我发布的课程（讲师 / 企业，role=1）。
     *
     * <p>单段路径不会被 {@code /{id}} 抢走：Spring 的模式匹配里精确字面量优先于路径变量，
     * {@code /mine} 早就是同样的写法，已在线验证过。
     */
    @GetMapping("/my-published")
    public Result<List<CourseVO>> myPublished() {
        return Result.ok(courseService.myPublished(UserContext.getUserId()));
    }

    @PostMapping("/progress")
    public Result<Void> saveProgress(@RequestBody StudyProgressDTO dto) {
        courseService.saveProgress(UserContext.getUserId(), dto);
        return Result.ok();
    }

    /**
     * 逐章播放位置上报（契约 N07）。
     *
     * <p>这是学习页的节流上报入口：播放器每十几秒打一次，位置单调不减，
     * 到 90% 自动把该章标记完成，然后返回重算后的课程进度。
     */
    @PostMapping("/progress/chapter")
    public Result<ChapterProgressVO> reportChapter(@Validated @RequestBody ChapterProgressDTO dto) {
        Long userId = UserContext.getUserId();
        BigDecimal progress = progressService.reportChapterPosition(
                userId, dto.getCourseId(), dto.getChapterId(), dto.getPosition(), dto.getDuration());
        // completed 用「重算后的真实状态」回答，而不是「本次有没有触发 markCompleted」：
        // 学员第二次上报同一章时前者仍是 true，后者会是 false，前端拿到 false 会误以为掉进度。
        boolean completed = progressService.isChapterCompleted(userId, dto.getCourseId(), dto.getChapterId());
        return Result.ok(new ChapterProgressVO(progress, completed));
    }

    /**
     * 手动标记章节完成（契约 N08，仅限无视频章节）。
     *
     * <p>有视频的章节调用会被拒：「该章节有视频，需播放到 90% 自动完成」。
     */
    @PostMapping("/chapter/{chapterId}/complete")
    public Result<ChapterProgressVO> markChapterComplete(@PathVariable Long chapterId,
                                                         @Validated @RequestBody ChapterCompleteDTO dto) {
        Long userId = UserContext.getUserId();
        BigDecimal progress = progressService.markChapterCompleted(userId, dto.getCourseId(), chapterId);
        return Result.ok(new ChapterProgressVO(progress, Boolean.TRUE));
    }

    /**
     * 我的学习进度汇总（契约 N09）：进度、已完成/总章节数、学完时间与逐章状态。
     */
    @GetMapping("/{id}/progress")
    public Result<CourseProgressVO> progress(@PathVariable Long id) {
        return Result.ok(courseService.courseProgress(UserContext.getUserId(), id));
    }

    /**
     * 讲师申请上架课程。
     *
     * <p>{@code data} 返回新建课程的 ID（T-B1-16）：发布成功后前端要直接跳详情，
     * 以前返回 null 时只能重新拉一遍「我发布的课程」再猜哪条是刚提交的。
     */
    @PostMapping("/applyList")
    public Result<Long> applyList(@Validated @RequestBody CourseApplyDTO dto) {
        return Result.ok(courseService.applyList(UserContext.getUserId(), dto));
    }

    /**
     * 上传课程封面（契约 N03，≤2MB）。
     *
     * <p>落盘目录是命名卷里的 {@code course-cover}，不是宿主机只读挂载的 {@code cover}。
     */
    @PostMapping("/upload/cover")
    public Result<UploadVO> uploadCover(@RequestParam("file") MultipartFile file) {
        return Result.ok(uploadService.uploadCover(file));
    }

    /**
     * 上传课程视频（契约 N04，≤200MB）。
     *
     * <p>容器内没有 ffmpeg，时长由前端读取 {@code <video>.duration} 后随申请表单提交。
     */
    @PostMapping("/upload/video")
    public Result<UploadVO> uploadVideo(@RequestParam("file") MultipartFile file) {
        return Result.ok(uploadService.uploadVideo(file));
    }

    /** 上传图文章节内嵌图片（≤5MB）。 */
    @PostMapping("/upload/image")
    public Result<UploadVO> uploadImage(@RequestParam("file") MultipartFile file) {
        return Result.ok(uploadService.uploadChapterImage(file));
    }

    /** 上传章节附件（≤20MB，PDF/Word/PPT/Excel/ZIP/TXT/MD）。 */
    @PostMapping("/upload/file")
    public Result<UploadVO> uploadFile(@RequestParam("file") MultipartFile file) {
        return Result.ok(uploadService.uploadChapterFile(file));
    }

    /** 提交 / 修改课程评价（契约 N05）。 */
    @PostMapping("/{id}/review")
    public Result<Void> review(@PathVariable Long id, @Validated @RequestBody ReviewDTO dto) {
        reviewService.submit(UserContext.getUserId(), id, dto);
        return Result.ok();
    }

    /** 课程评价列表（契约 N06，公开）。 */
    @GetMapping("/{id}/reviews")
    public Result<PageResult<ReviewVO>> reviews(@PathVariable Long id,
                                                @RequestParam(defaultValue = "1") long page,
                                                @RequestParam(defaultValue = "10") long size) {
        return Result.ok(reviewService.list(id, page, size));
    }

    @PostMapping("/offline")
    public Result<Void> offline(@RequestParam Long courseId, @RequestParam(required = false) String reason) {
        courseService.offline(UserContext.getUserId(), courseId, reason);
        return Result.ok();
    }
}
