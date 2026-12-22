package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.RefundOrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * Mapper for t_refund_order with uk_order_no anti-duplicate protection and CAS state updates.
 */
@Mapper
public interface RefundOrderMapper extends BaseMapper<RefundOrderEntity> {

    @Select("SELECT * FROM t_refund_order WHERE order_no = #{orderNo} LIMIT 1")
    RefundOrderEntity selectByOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM t_refund_order WHERE pay_no = #{payNo} LIMIT 1")
    RefundOrderEntity selectByPayNo(@Param("payNo") String payNo);

    @Select("SELECT * FROM t_refund_order WHERE refund_no = #{refundNo} LIMIT 1")
    RefundOrderEntity selectByRefundNo(@Param("refundNo") String refundNo);

    @Update("UPDATE t_refund_order " +
            "SET status = #{targetStatus}, " +
            "channel_refund_no = COALESCE(#{channelRefundNo}, channel_refund_no), " +
            "refunded_at = COALESCE(#{refundedAt}, refunded_at), " +
            "updated_at = NOW() " +
            "WHERE refund_no = #{refundNo} AND status = #{expectedStatus}")
    int casUpdateStatus(
            @Param("refundNo") String refundNo,
            @Param("expectedStatus") int expectedStatus,
            @Param("targetStatus") int targetStatus,
            @Param("channelRefundNo") String channelRefundNo,
            @Param("refundedAt") LocalDateTime refundedAt);
}
