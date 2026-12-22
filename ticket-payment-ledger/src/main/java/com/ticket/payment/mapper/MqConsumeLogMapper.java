package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.MqConsumeLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * Mapper for t_mq_consume_log (UNIQUE KEY uk_group_idem guarantees exactly-once side effects).
 */
@Mapper
public interface MqConsumeLogMapper extends BaseMapper<MqConsumeLogEntity> {
}
