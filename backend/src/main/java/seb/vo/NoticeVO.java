package seb.vo;

import lombok.Data;
import seb.entity.Notification;

import java.time.LocalDateTime;

/** 站内通知对外视图。 */
@Data
public class NoticeVO {

    private Long id;
    private String type;
    private String title;
    private String content;
    private String bizType;
    private Long bizId;
    /** 前端读这个字段决定未读小圆点；字段名用 read，不是 readFlag */
    private Boolean read;
    private LocalDateTime readTime;
    private LocalDateTime createTime;

    /**
     * @param n 通知实体
     * @return 视图对象；{@code n} 为 null 时返回 null
     */
    public static NoticeVO of(Notification n) {
        if (n == null) return null;
        NoticeVO vo = new NoticeVO();
        vo.setId(n.getId());
        vo.setType(n.getType());
        vo.setTitle(n.getTitle());
        vo.setContent(n.getContent());
        vo.setBizType(n.getBizType());
        vo.setBizId(n.getBizId());
        vo.setRead(n.getReadFlag() != null && n.getReadFlag() == 1);
        vo.setReadTime(n.getReadTime());
        vo.setCreateTime(n.getCreateTime());
        return vo;
    }
}
