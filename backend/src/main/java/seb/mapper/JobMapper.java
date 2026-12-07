package seb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import seb.entity.Job;

public interface JobMapper extends BaseMapper<Job> {

    /**
     * 投递人数 +1（数据库侧自增，避免读-改-写）。
     *
     * <p>由 {@code JobServiceImpl#apply} 在插入投递记录后调用。
     * 故意不写成「查出来 +1 再 updateById」：那样两个并发投递会读到同一个旧值，
     * 后写的把先写的覆盖掉，计数少算；而且会把整行所有列一起回写，
     * 与知识库同步任务（{@code JobKnowledgeSyncJob}）互相踩。
     *
     * @param id 职位ID
     * @return 影响行数；0 表示职位不存在
     */
    @Update("UPDATE job SET apply_count = apply_count + 1 WHERE id = #{id}")
    int increaseApplyCount(@Param("id") Long id);

    /**
     * 收藏人数 +1（数据库侧自增）。
     *
     * <p>由 {@code JobServiceImpl#collect} 在插入 {@code job_collect} 之后调用，
     * 理由同 {@link #increaseApplyCount}：并发收藏不该互相覆盖。
     *
     * @param id 职位ID
     * @return 影响行数；0 表示职位不存在
     */
    @Update("UPDATE job SET collect_count = collect_count + 1 WHERE id = #{id}")
    int increaseCollectCount(@Param("id") Long id);

    /**
     * 收藏人数 -1，用 {@code GREATEST(..., 0)} 兜住下溢。
     *
     * <p>为什么要防下溢：{@code collect_count} 是冗余计数，历史数据里它可能已经是 0
     * （这个字段长期没被维护过），而用户手里可能还留着取消收藏的按钮。
     * 无符号整数减到 -1 会抛 1690 BIGINT UNSIGNED value is out of range，
     * 直接把这个接口打成 500——用户只是取消个收藏，不该看到系统异常。
     *
     * @param id 职位ID
     * @return 影响行数；0 表示职位不存在
     */
    @Update("UPDATE job SET collect_count = GREATEST(collect_count - 1, 0) WHERE id = #{id}")
    int decreaseCollectCount(@Param("id") Long id);
}
