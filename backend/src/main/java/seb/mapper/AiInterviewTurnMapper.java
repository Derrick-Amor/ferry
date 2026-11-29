package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import seb.entity.AiInterviewTurn;

import java.util.List;

/**
 * {@code ai_interview_turn} 的数据访问。
 *
 * <p>写回答用条件 UPDATE（{@code AND answer IS NULL AND voided = 0}）而不是
 * 「先查再改」：这条语句本身就是一次原子 CAS，比 {@code SELECT ... FOR UPDATE}
 * 轻，也不会把行锁拖到模型调用里（那会把连接池占满）。
 */
public interface AiInterviewTurnMapper extends BaseMapper<AiInterviewTurn> {

    /**
     * 下一个轮次序号。
     *
     * @param interviewId 面试ID
     * @return {@code MAX(seq)+1}，空会话返回 1
     */
    @Select("SELECT COALESCE(MAX(`seq`), 0) + 1 FROM `ai_interview_turn` WHERE `interview_id` = #{interviewId}")
    int selectNextSeq(@Param("interviewId") Long interviewId);

    /**
     * 当前待答轮次：{@code answer IS NULL AND voided = 0} 中 seq 最大的一条。
     *
     * @param interviewId 面试ID
     * @return 待答轮次，没有则 null
     */
    @Select("SELECT * FROM `ai_interview_turn` "
            + "WHERE `interview_id` = #{interviewId} AND `answer` IS NULL AND `voided` = 0 "
            + "ORDER BY `seq` DESC LIMIT 1")
    AiInterviewTurn selectPending(@Param("interviewId") Long interviewId);

    /**
     * 全部已答轮次（按 seq 升序，不含作废）。
     *
     * @param interviewId 面试ID
     * @return 已答轮次
     */
    @Select("SELECT * FROM `ai_interview_turn` "
            + "WHERE `interview_id` = #{interviewId} AND `answer` IS NOT NULL AND `voided` = 0 "
            + "ORDER BY `seq` ASC")
    List<AiInterviewTurn> selectAnsweredTurns(@Param("interviewId") Long interviewId);

    /**
     * 全部轮次（按 seq 升序，包含已作废的，供详情页与换题审计）。
     *
     * @param interviewId 面试ID
     * @return 轮次列表
     */
    @Select("SELECT * FROM `ai_interview_turn` WHERE `interview_id` = #{interviewId} ORDER BY `seq` ASC")
    List<AiInterviewTurn> selectByInterview(@Param("interviewId") Long interviewId);

    /**
     * 已用的换题次数。
     *
     * @param interviewId 面试ID
     * @return 作废轮次数
     */
    @Select("SELECT COUNT(*) FROM `ai_interview_turn` WHERE `interview_id` = #{interviewId} AND `voided` = 1")
    int countVoided(@Param("interviewId") Long interviewId);

    /**
     * 整场已用追问次数。
     *
     * @param interviewId 面试ID
     * @return 追问轮次数（不含作废）
     */
    @Select("SELECT COUNT(*) FROM `ai_interview_turn` "
            + "WHERE `interview_id` = #{interviewId} AND `parent_seq` IS NOT NULL AND `voided` = 0")
    int countFollowup(@Param("interviewId") Long interviewId);

    /**
     * 某个主题位已用追问次数。
     *
     * @param interviewId 面试ID
     * @param topic       主题位
     * @return 该主题位的追问轮次数（不含作废）
     */
    @Select("SELECT COUNT(*) FROM `ai_interview_turn` "
            + "WHERE `interview_id` = #{interviewId} AND `topic` = #{topic} "
            + "AND `parent_seq` IS NOT NULL AND `voided` = 0")
    int countFollowupOfTopic(@Param("interviewId") Long interviewId, @Param("topic") String topic);

    /**
     * 写入回答（CAS：只有未答且未作废的轮次才能写）。
     *
     * @param id          轮次ID
     * @param answer      回答原文
     * @param answerChars 去空白后的字数
     * @return 影响行数，0 表示已被别人答过或已作废
     */
    @Update("UPDATE `ai_interview_turn` SET `answer` = #{answer}, `answer_chars` = #{answerChars}, "
            + "`answer_time` = NOW() "
            + "WHERE `id` = #{id} AND `answer` IS NULL AND `voided` = 0")
    int markAnswered(@Param("id") Long id, @Param("answer") String answer, @Param("answerChars") int answerChars);

    /**
     * 写入反问轮的 AI 回答。
     *
     * @param id      轮次ID
     * @param aiReply AI 回答文本
     * @return 影响行数
     */
    @Update("UPDATE `ai_interview_turn` SET `ai_reply` = #{aiReply} WHERE `id` = #{id}")
    int updateAiReply(@Param("id") Long id, @Param("aiReply") String aiReply);

    /**
     * 写入评分结果。
     *
     * @param id          轮次ID
     * @param gradeStatus 0 未评估 / 1 已评估 / 2 评估失败
     * @param gradeJson   评分 JSON，降级时为 null
     * @return 影响行数
     */
    @Update("UPDATE `ai_interview_turn` SET `grade_status` = #{gradeStatus}, `grade_json` = #{gradeJson} "
            + "WHERE `id` = #{id}")
    int updateGrade(@Param("id") Long id, @Param("gradeStatus") int gradeStatus, @Param("gradeJson") String gradeJson);

    /**
     * 作废当前未答轮次（换一题）。只有未答的才能作废，已答的不可撤销。
     *
     * @param interviewId 面试ID
     * @param seq         轮次序号
     * @return 影响行数，0 表示该题已答或不存在
     */
    @Update("UPDATE `ai_interview_turn` SET `voided` = 1 "
            + "WHERE `interview_id` = #{interviewId} AND `seq` = #{seq} AND `answer` IS NULL AND `voided` = 0")
    int voidPending(@Param("interviewId") Long interviewId, @Param("seq") int seq);
}
