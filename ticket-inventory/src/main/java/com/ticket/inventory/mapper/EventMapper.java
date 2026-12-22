package com.ticket.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.inventory.entity.EventEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface EventMapper extends BaseMapper<EventEntity> {

    @Select("SELECT id, event_id, title, venue, city, show_time, sale_start_time, sale_end_time, " +
            "per_user_limit, status, created_at, updated_at FROM t_event WHERE event_id = #{eventId}")
    EventEntity selectByEventId(@Param("eventId") Long eventId);

    @Update("UPDATE t_event SET status = #{status}, updated_at = NOW() WHERE event_id = #{eventId}")
    int updateStatusByEventId(@Param("eventId") Long eventId, @Param("status") Integer status);
}
