package com.ticket.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.inventory.entity.TicketTierEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TicketTierMapper extends BaseMapper<TicketTierEntity> {

    @Select("SELECT id, tier_id, event_id, tier_name, price_fen, total_stock, bucket_count, created_at " +
            "FROM t_ticket_tier WHERE event_id = #{eventId} ORDER BY tier_id ASC")
    List<TicketTierEntity> selectByEventId(@Param("eventId") Long eventId);

    @Select("SELECT id, tier_id, event_id, tier_name, price_fen, total_stock, bucket_count, created_at " +
            "FROM t_ticket_tier WHERE tier_id = #{tierId}")
    TicketTierEntity selectByTierId(@Param("tierId") Long tierId);

    @Select("SELECT t.id, t.tier_id, t.event_id, t.tier_name, t.price_fen, t.total_stock, t.bucket_count, t.created_at " +
            "FROM t_ticket_tier t INNER JOIN t_event e ON t.event_id = e.event_id " +
            "WHERE e.status = #{eventStatus} ORDER BY t.tier_id ASC")
    List<TicketTierEntity> selectTiersByEventStatus(@Param("eventStatus") int eventStatus);
}
