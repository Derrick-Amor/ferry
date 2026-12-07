package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import seb.entity.AiInterview;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code ai_interview} 的数据访问。
 *
 * <p>状态写入全部是 CAS（带 {@code AND status = 期望值} 的 UPDATE），
 * 返回影响行数表示「是否抢到这次转移」。这样即使两个请求同时到达，
 * 也只有一个能把 1 改成 2，另一个拿到 0 行后走「已被别人完成」的分支。
 */
public interface AiInterviewMapper extends BaseMapper<AiInterview> {

    /**
     * 该用户的最高分记录（只统计新报告，legacy 不参与——旧口径不可比）。
     *
     * <p>返回整行而不是 {@code MAX(score)}，因为列表页要同时展示「最高分 + 那场的岗位名」：
     * 用子查询拿 MAX 再按 job_id 猜，遇到并列分会指错岗位。
     * 排序按 {@code score DESC, finish_time ASC}——并列时先达到的那个更有说服力。
     *
     * @param userId 用户ID
     * @return 单行 {@code {score, jobId}}；无记录时为 null
     */
    @Select("SELECT `score` AS score, `job_id` AS jobId FROM `ai_interview` "
            + "WHERE `user_id` = #{userId} AND `status` = 2 AND `report_json` IS NOT NULL "
            + "ORDER BY `score` DESC, `finish_time` ASC LIMIT 1")
    Map<String, Object> selectBest(@Param("userId") Long userId);

    /**
     * 状态 CAS 转移。
     *
     * @param id   面试ID
     * @param from 期望的当前状态
     * @param to   目标状态
     * @return 影响行数，0 表示没抢到
     */
    @Update("UPDATE `ai_interview` SET `status` = #{to} WHERE `id` = #{id} AND `status` = #{from}")
    int casStatus(@Param("id") Long id, @Param("from") int from, @Param("to") int to);

    /**
     * 报告落库 + 状态 1→2 的 CAS。写分数与写状态必须同一条语句，
     * 否则会出现「分数写进去了但状态没变」的半截记录。
     *
     * @param id         面试ID
     * @param reportJson 报告 JSON
     * @param score      总分，样本不足时为 null
     * @param tech       技术准确度，可 null
     * @param structure  表达结构，可 null
     * @param match      岗位匹配度，可 null
     * @param finishTime 完成时间（null 时由 SQL 取 NOW()）
     * @return 影响行数，0 表示已被别人先置 2
     */
    @Update("UPDATE `ai_interview` SET `status` = 2, `score` = #{score}, `tech_score` = #{tech}, "
            + "`structure_score` = #{structure}, `match_score` = #{match}, "
            + "`report_json` = #{reportJson}, `finish_time` = COALESCE(#{finishTime}, NOW()) "
            + "WHERE `id` = #{id} AND `status` = 1")
    int markFinished(@Param("id") Long id,
                     @Param("reportJson") String reportJson,
                     @Param("score") BigDecimal score,
                     @Param("tech") BigDecimal tech,
                     @Param("structure") BigDecimal structure,
                     @Param("match") BigDecimal match,
                     @Param("finishTime") LocalDateTime finishTime);

    /**
     * 批量取每个会话的有效轮次数（{@code voided=0}），给列表页用，避免 N+1。
     *
     * @param ids 面试ID集合，不得为空
     * @return 每行 {@code {interviewId, cnt}}
     */
    @Select("<script>"
            + "SELECT `interview_id` AS interviewId, COUNT(*) AS cnt FROM `ai_interview_turn` "
            + "WHERE `voided` = 0 AND `interview_id` IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "GROUP BY `interview_id`"
            + "</script>")
    List<Map<String, Object>> selectTurnCountMap(@Param("ids") List<Long> ids);
}
