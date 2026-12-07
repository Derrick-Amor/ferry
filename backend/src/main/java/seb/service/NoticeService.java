package seb.service;

import seb.common.PageResult;
import seb.vo.NoticeVO;

import java.util.Collection;

/**
 * 站内通知（PRD §5.4 N1~N5）。
 *
 * <p>只做站内：列表 + 未读数 + 已读。不发邮件/短信/推送。
 * 通知是「副产物」，发送失败不应该让主业务（下架、审核）回滚——
 * 调用方在事务内调用时，写库仍在同一事务里，保证「下架成功必有通知」。
 */
public interface NoticeService {

    /**
     * 给单个用户发一条通知。
     *
     * @param userId  收件人；为 null 时静默跳过（历史数据可能没有发布者）
     * @param type    通知类型（必须是 V5 chk_notification_type 里的值）
     * @param title   标题
     * @param content 正文
     * @param bizType 关联对象类型：course / job / apply
     * @param bizId   关联对象ID
     */
    void send(Long userId, String type, String title, String content, String bizType, Long bizId);

    /**
     * 批量发送（一人一条），每批 500 条，避免一次事务里塞进上万行。
     *
     * @param userIds 收件人集合
     * @param type    通知类型
     * @param title   标题
     * @param content 正文
     * @param bizType 关联对象类型
     * @param bizId   关联对象ID
     */
    void sendBatch(Collection<Long> userIds, String type, String title, String content, String bizType, Long bizId);

    PageResult<NoticeVO> list(Long userId, long page, long size, boolean unreadOnly);

    long unreadCount(Long userId);

    void markRead(Long userId, Long noticeId);

    /** @return 本次标记为已读的条数 */
    int markAllRead(Long userId);
}
