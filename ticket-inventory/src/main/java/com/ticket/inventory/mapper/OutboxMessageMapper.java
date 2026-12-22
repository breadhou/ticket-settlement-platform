package com.ticket.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.inventory.entity.OutboxMessageEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OutboxMessageMapper extends BaseMapper<OutboxMessageEntity> {

    @Select("SELECT id, msg_id, biz_type, biz_key, topic, tag, payload, trace_id, status, retry_count, " +
            "next_retry_time, created_at, updated_at FROM t_outbox_message " +
            "WHERE status = 0 AND next_retry_time <= NOW() ORDER BY id ASC LIMIT #{limit}")
    List<OutboxMessageEntity> selectPendingMessages(@Param("limit") int limit);

    @Update("UPDATE t_outbox_message SET status = 1, updated_at = NOW() WHERE id = #{id} AND status = 0")
    int markSent(@Param("id") Long id);

    @Update("UPDATE t_outbox_message SET status = #{status}, retry_count = #{retryCount}, " +
            "next_retry_time = #{nextRetryTime}, updated_at = NOW() WHERE id = #{id}")
    int markRetry(
            @Param("id") Long id,
            @Param("status") int status,
            @Param("retryCount") int retryCount,
            @Param("nextRetryTime") LocalDateTime nextRetryTime);

    @Select("SELECT COUNT(*) FROM t_outbox_message WHERE status = 0")
    long countPending();
}
