package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.PaymentOrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Mapper for t_payment_order enforcing strict SQL CAS state transitions with optimistic version increment.
 */
@Mapper
public interface PaymentOrderMapper extends BaseMapper<PaymentOrderEntity> {

    @Select("SELECT * FROM t_payment_order WHERE pay_no = #{payNo} LIMIT 1")
    PaymentOrderEntity selectByPayNo(@Param("payNo") String payNo);

    @Select("SELECT * FROM t_payment_order WHERE order_no = #{orderNo} LIMIT 1")
    PaymentOrderEntity selectByOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM t_payment_order WHERE created_at >= #{start} AND created_at < #{end}")
    List<PaymentOrderEntity> selectByCreatedDateRange(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    @Update("UPDATE t_payment_order " +
            "SET status = #{targetStatus}, channel_trade_no = #{channelTradeNo}, paid_at = #{paidAt}, " +
            "version = version + 1, updated_at = NOW() " +
            "WHERE pay_no = #{payNo} AND status = #{expectedStatus}")
    int casMarkPaid(
            @Param("payNo") String payNo,
            @Param("expectedStatus") int expectedStatus,
            @Param("targetStatus") int targetStatus,
            @Param("channelTradeNo") String channelTradeNo,
            @Param("paidAt") LocalDateTime paidAt);

    @Update("UPDATE t_payment_order " +
            "SET status = #{targetStatus}, " +
            "channel_trade_no = COALESCE(channel_trade_no, #{channelTradeNo}), " +
            "paid_at = COALESCE(paid_at, #{paidAt}), " +
            "version = version + 1, updated_at = NOW() " +
            "WHERE pay_no = #{payNo} AND status = #{expectedStatus}")
    int casMarkRefundingWithChannelTradeNo(
            @Param("payNo") String payNo,
            @Param("expectedStatus") int expectedStatus,
            @Param("targetStatus") int targetStatus,
            @Param("channelTradeNo") String channelTradeNo,
            @Param("paidAt") LocalDateTime paidAt);

    @Update("UPDATE t_payment_order " +
            "SET status = #{targetStatus}, version = version + 1, updated_at = NOW() " +
            "WHERE pay_no = #{payNo} AND status = #{expectedStatus}")
    int casUpdateStatus(
            @Param("payNo") String payNo,
            @Param("expectedStatus") int expectedStatus,
            @Param("targetStatus") int targetStatus);
}
