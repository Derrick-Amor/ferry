package seb.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("study_record")
public class StudyRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long courseId;
    private Long chapterId;
    private BigDecimal progress;
    private LocalDateTime lastTime;

    /**
     * 课程学完时间：首次达 100.00 时写入，之后不回退。
     *
     * <p>PRD §5.2 规定「是否学完」看这个字段非空，而不是看 {@code progress == 100}：
     * 讲师后来加了新章节时 {@code progress} 会被重算成 66.67，但「曾经学完」是既成事实，
     * 不该因此消失。V4 起才有这一列。
     */
    private LocalDateTime finishTime;
}
