package com.ticket.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.entity.OutboxMessageEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Mapper for db_ticket_order.t_outbox_message.
 */
@Mapper
public interface OutboxMessageMapper extends BaseMapper<OutboxMessageEntity> {

    @Select("SELECT * FROM t_outbox_message WHERE status = 0 AND next_retry_time <= #{now} ORDER BY id ASC LIMIT #{limit}")
    List<OutboxMessageEntity> selectPendingBatch(@Param("now") LocalDateTime now,
                                                 @Param("limit") int limit);

    @Update("UPDATE t_outbox_message SET status = 1, updated_at = NOW() WHERE msg_id = #{msgId} AND status = 0")
    int markSent(@Param("msgId") String msgId);

    @Update("UPDATE t_outbox_message SET retry_count = #{retryCount}, next_retry_time = #{nextRetryTime}, updated_at = NOW() " +
            "WHERE msg_id = #{msgId} AND status = 0")
    int markRetryFailed(@Param("msgId") String msgId,
                        @Param("retryCount") int retryCount,
                        @Param("nextRetryTime") LocalDateTime nextRetryTime);

    @Update("UPDATE t_outbox_message SET status = 2, retry_count = #{retryCount}, updated_at = NOW() " +
            "WHERE msg_id = #{msgId} AND status = 0")
    int markDead(@Param("msgId") String msgId,
                 @Param("retryCount") int retryCount);

    @Select("SELECT COUNT(*) FROM t_outbox_message WHERE status = 0")
    long countPending();
}
