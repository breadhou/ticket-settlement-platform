package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.OutboxMessageEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Mapper for t_outbox_message supporting exponential backoff relay and pending gauge metrics.
 */
@Mapper
public interface OutboxMessageMapper extends BaseMapper<OutboxMessageEntity> {

    @Select("SELECT * FROM t_outbox_message " +
            "WHERE status = 0 AND next_retry_time <= #{now} " +
            "ORDER BY id ASC LIMIT #{limit}")
    List<OutboxMessageEntity> selectDuePendingMessages(
            @Param("now") LocalDateTime now,
            @Param("limit") int limit);

    @Update("UPDATE t_outbox_message SET status = 1, updated_at = NOW() WHERE id = #{id} AND status = 0")
    int casMarkSent(@Param("id") Long id);

    @Update("UPDATE t_outbox_message " +
            "SET status = #{status}, retry_count = #{retryCount}, next_retry_time = #{nextRetryTime}, updated_at = NOW() " +
            "WHERE id = #{id} AND status = 0")
    int casMarkRetryOrDead(
            @Param("id") Long id,
            @Param("status") int status,
            @Param("retryCount") int retryCount,
            @Param("nextRetryTime") LocalDateTime nextRetryTime);

    @Select("SELECT COUNT(1) FROM t_outbox_message WHERE status = 0")
    long countPending();
}
