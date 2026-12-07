package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.stereotype.Service;
import seb.common.BusinessException;
import seb.common.PageResult;
import seb.entity.Notification;
import seb.mapper.NotificationMapper;
import seb.service.NoticeService;
import seb.vo.NoticeVO;

import jakarta.annotation.Resource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

@Service
public class NoticeServiceImpl implements NoticeService {

    @Resource private NotificationMapper notificationMapper;

    @Override
    public void send(Long userId, String type, String title, String content, String bizType, Long bizId) {
        if (userId == null) return;
        Notification n = new Notification();
        n.setUserId(userId);
        n.setType(type);
        n.setTitle(title);
        n.setContent(content);
        n.setBizType(bizType);
        n.setBizId(bizId);
        n.setReadFlag(0);
        notificationMapper.insert(n);
    }

    @Override
    public void sendBatch(Collection<Long> userIds, String type, String title, String content,
                          String bizType, Long bizId) {
        if (userIds == null || userIds.isEmpty()) return;
        // 去重：同一门课可能因为多次支付产生重复关系行（历史数据），一人只该收一条
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(userIds));
        for (Long uid : ids) {
            send(uid, type, title, content, bizType, bizId);
        }
    }

    @Override
    public PageResult<NoticeVO> list(Long userId, long page, long size, boolean unreadOnly) {
        if (userId == null) return new PageResult<>(List.of(), 0);
        LambdaQueryWrapper<Notification> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Notification::getUserId, userId);
        if (unreadOnly) wrapper.eq(Notification::getReadFlag, 0);
        // id 兜底：同一秒内发出的批量通知 create_time 完全相同，只按时间排序翻页会抖
        wrapper.orderByDesc(Notification::getCreateTime).orderByDesc(Notification::getId);
        Page<Notification> p = notificationMapper.selectPage(new Page<>(page, size), wrapper);
        return new PageResult<>(p.getRecords().stream().map(NoticeVO::of).toList(), p.getTotal());
    }

    @Override
    public long unreadCount(Long userId) {
        if (userId == null) return 0;
        Long c = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0));
        return c == null ? 0 : c;
    }

    @Override
    public void markRead(Long userId, Long noticeId) {
        Notification n = notificationMapper.selectById(noticeId);
        // 不区分「不存在」与「不是你的」：区分了就能靠 id 探测别人有没有通知
        if (n == null || userId == null || !userId.equals(n.getUserId())) {
            throw new BusinessException("通知不存在");
        }
        if (n.getReadFlag() != null && n.getReadFlag() == 1) return;
        n.setReadFlag(1);
        n.setReadTime(LocalDateTime.now());
        notificationMapper.updateById(n);
    }

    @Override
    public int markAllRead(Long userId) {
        if (userId == null) return 0;
        // 用列名字符串而不是 lambda：批量更新只需要三列，字符串写法更短，
        // 也让这个方法的单测不必初始化 MyBatis-Plus 的 TableInfo 缓存。
        UpdateWrapper<Notification> wrapper = new UpdateWrapper<>();
        wrapper.eq("user_id", userId)
                .eq("read_flag", 0)
                .set("read_flag", 1)
                .set("read_time", LocalDateTime.now());
        return notificationMapper.update(null, wrapper);
    }
}
