package seb.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import seb.common.BusinessException;
import seb.entity.Notification;
import seb.mapper.NotificationMapper;
import seb.service.impl.NoticeServiceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 站内通知（A-1）的单测：未读计数、越权已读、批量已读。 */
class NoticeServiceImplTest {

    private static final Long USER_ID = 5L;

    private NotificationMapper notificationMapper;
    private NoticeServiceImpl service;

    @BeforeEach
    void setUp() {
        notificationMapper = mock(NotificationMapper.class);
        service = new NoticeServiceImpl();
        ReflectionTestUtils.setField(service, "notificationMapper", notificationMapper);
    }

    @Test
    @DisplayName("未读数：没有通知时为 0，不返回 null")
    void unreadCountHandlesNull() {
        when(notificationMapper.selectCount(any(Wrapper.class))).thenReturn(null);
        assertThat(service.unreadCount(USER_ID)).isZero();
    }

    @Test
    @DisplayName("标记已读：只能读自己的通知")
    void markReadRejectsOtherUsersNotice() {
        Notification other = new Notification();
        other.setId(1L);
        other.setUserId(999L);
        when(notificationMapper.selectById(1L)).thenReturn(other);

        assertThatThrownBy(() -> service.markRead(USER_ID, 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("通知不存在");
        verify(notificationMapper, never()).updateById(any(Notification.class));
    }

    @Test
    @DisplayName("标记已读：写 read_flag=1 与 read_time")
    void markReadSetsFlag() {
        Notification mine = new Notification();
        mine.setId(2L);
        mine.setUserId(USER_ID);
        mine.setReadFlag(0);
        when(notificationMapper.selectById(2L)).thenReturn(mine);

        service.markRead(USER_ID, 2L);

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper).updateById(captor.capture());
        assertThat(captor.getValue().getReadFlag()).isEqualTo(1);
        assertThat(captor.getValue().getReadTime()).isNotNull();
    }

    @Test
    @DisplayName("全部已读：返回受影响条数")
    void markAllReadReturnsUpdated() {
        when(notificationMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(3);
        assertThat(service.markAllRead(USER_ID)).isEqualTo(3);
    }

    @Test
    @DisplayName("发送：收件人为空时静默跳过，不写脏行")
    void sendSkipsNullUser() {
        service.send(null, "course_offline", "t", "c", "course", 1L);
        verify(notificationMapper, never()).insert(any(Notification.class));
    }
}
