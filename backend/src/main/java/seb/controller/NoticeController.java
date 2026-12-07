package seb.controller;

import seb.auth.UserContext;
import seb.common.PageResult;
import seb.common.Result;
import seb.service.NoticeService;
import seb.vo.NoticeVO;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import java.util.Map;

/** 站内通知（契约 N10~N13）：列表 / 未读数 / 单条已读 / 全部已读。 */
@RestController
@RequestMapping("/api/notice")
public class NoticeController {

    @Resource
    private NoticeService noticeService;

    @GetMapping("/list")
    public Result<PageResult<NoticeVO>> list(@RequestParam(defaultValue = "1") long page,
                                             @RequestParam(defaultValue = "10") long size,
                                             @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return Result.ok(noticeService.list(UserContext.getUserId(), page, size, unreadOnly));
    }

    @GetMapping("/unread-count")
    public Result<Map<String, Long>> unreadCount() {
        return Result.ok(Map.of("count", noticeService.unreadCount(UserContext.getUserId())));
    }

    @PutMapping("/{id}/read")
    public Result<Void> markRead(@PathVariable Long id) {
        noticeService.markRead(UserContext.getUserId(), id);
        return Result.ok();
    }

    @PutMapping("/read-all")
    public Result<Map<String, Integer>> markAllRead() {
        return Result.ok(Map.of("updated", noticeService.markAllRead(UserContext.getUserId())));
    }
}
