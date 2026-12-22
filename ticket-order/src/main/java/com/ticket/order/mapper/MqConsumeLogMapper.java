package com.ticket.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.entity.MqConsumeLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * Mapper for db_ticket_order.t_mq_consume_log.
 */
@Mapper
public interface MqConsumeLogMapper extends BaseMapper<MqConsumeLogEntity> {
}
