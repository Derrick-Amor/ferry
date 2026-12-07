package seb.controller;

import seb.common.PageResult;
import seb.common.Result;
import seb.dto.GrantEnrollDTO;
import seb.dto.ReasonDTO;
import seb.vo.CourseChangeVO;
import seb.vo.OrderDetailVO;
import seb.vo.CourseVO;
import seb.vo.JobVO;
import seb.vo.OrderVO;
import seb.service.AdminService;
import seb.service.ApplyService;
import seb.vo.UserVO;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    @Resource
    private AdminService adminService;

    @Resource
    private ApplyService applyService;

    /** 查看「课程内容修改申请」的线上版本与待审核新内容（V8）。 */
    @GetMapping("/course-change/{id}")
    public Result<CourseChangeVO> courseChange(@PathVariable Long id) {
        return Result.ok(applyService.courseChange(id));
    }

    @GetMapping("/user/list")
    public Result<PageResult<UserVO>> userList(@RequestParam(required = false) String keyword,
                                               @RequestParam(required = false) Integer role,
                                               @RequestParam(required = false) Integer status,
                                               @RequestParam(defaultValue = "1") long page,
                                               @RequestParam(defaultValue = "10") long size) {
        return Result.ok(adminService.userList(keyword, role, status, page, size));
    }

    @PutMapping("/user/status/{id}")
    public Result<Void> userStatus(@PathVariable Long id, @RequestParam Integer status) {
        adminService.userStatus(id, status);
        return Result.ok();
    }

    @GetMapping("/order/list")
    public Result<PageResult<OrderVO>> orderList(@RequestParam(required = false) Integer status,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(defaultValue = "1") long page,
                                                @RequestParam(defaultValue = "10") long size) {
        return Result.ok(adminService.orderList(status, keyword, page, size));
    }

    @GetMapping("/order/{id}")
    public Result<OrderDetailVO> orderDetail(@PathVariable Long id) {
        return Result.ok(adminService.orderDetail(id));
    }

    @PutMapping("/course/status/{id}")
    public Result<Void> courseStatus(@PathVariable Long id,
                                     @RequestParam Integer status,
                                     @RequestParam(required = false) String reason) {
        adminService.courseStatus(id, status, reason);
        return Result.ok();
    }

    @PutMapping("/job/status/{id}")
    public Result<Void> jobStatus(@PathVariable Long id,
                                  @RequestParam Integer status,
                                  @RequestParam(required = false) String reason) {
        adminService.jobStatus(id, status, reason);
        return Result.ok();
    }

    /** 管理员直接下架课程（必带理由，写申请流水并通知讲师）。 */
    @PostMapping("/course/offline/{id}")
    public Result<Void> offlineCourse(@PathVariable Long id, @Validated @RequestBody ReasonDTO dto) {
        adminService.offlineCourse(id, dto.getReason());
        return Result.ok();
    }

    /** 管理员直接下架职位（必带理由，写申请流水并通知发布企业）。 */
    @PostMapping("/job/offline/{id}")
    public Result<Void> offlineJob(@PathVariable Long id, @Validated @RequestBody ReasonDTO dto) {
        adminService.offlineJob(id, dto.getReason());
        return Result.ok();
    }

    /** 软删课程：不物理删、不级联删章节，已购学员保留学习记录。 */
    @DeleteMapping("/course/{id}")
    public Result<Void> deleteCourse(@PathVariable Long id, @Validated @RequestBody ReasonDTO dto) {
        adminService.softDeleteCourse(id, dto.getReason());
        return Result.ok();
    }

    /** 软删职位。 */
    @DeleteMapping("/job/{id}")
    public Result<Void> deleteJob(@PathVariable Long id, @Validated @RequestBody ReasonDTO dto) {
        adminService.softDeleteJob(id, dto.getReason());
        return Result.ok();
    }

    @PutMapping("/course/{id}/restore")
    public Result<Void> restoreCourse(@PathVariable Long id) {
        adminService.restoreCourse(id);
        return Result.ok();
    }

    @PutMapping("/job/{id}/restore")
    public Result<Void> restoreJob(@PathVariable Long id) {
        adminService.restoreJob(id);
        return Result.ok();
    }

    /** 报名人数一致性重算；不传 courseId 表示全库。 */
    @PostMapping("/course/enroll-count/recount")
    public Result<Map<String, Integer>> recount(@RequestBody(required = false) Map<String, Long> body) {
        Long courseId = body == null ? null : body.get("courseId");
        return Result.ok(Map.of("fixed", adminService.recountEnrollCount(courseId)));
    }

    /** 管理员授予学习权。 */
    @PostMapping("/enroll/grant")
    public Result<Map<String, Boolean>> grant(@Validated @RequestBody GrantEnrollDTO dto) {
        boolean granted = adminService.grantEnroll(dto.getUserId(), dto.getCourseId(), dto.getReason());
        return Result.ok(Map.of("granted", granted));
    }

    @GetMapping("/course/list")
    public Result<PageResult<CourseVO>> courseList(@RequestParam(required = false) Integer status,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) Boolean deleted,
                                                 @RequestParam(defaultValue = "1") long page,
                                                 @RequestParam(defaultValue = "10") long size) {
        return Result.ok(adminService.courseList(status, keyword, deleted, page, size));
    }

    @GetMapping("/job/list")
    public Result<PageResult<JobVO>> jobList(@RequestParam(required = false) Integer status,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Boolean deleted,
                                           @RequestParam(defaultValue = "1") long page,
                                           @RequestParam(defaultValue = "10") long size) {
        return Result.ok(adminService.jobList(status, keyword, deleted, page, size));
    }
}
