package com.ticket.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.entity.OrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Mapper for db_ticket_order.t_order with strict SQL CAS state transition guards.
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderEntity> {

    @Select("SELECT * FROM t_order WHERE order_no = #{orderNo} LIMIT 1")
    OrderEntity selectByOrderNo(@Param("orderNo") String orderNo);

    /**
     * CAS transition: UNPAID(10) -> CLOSED(50) or CANCELLED(40).
     */
    @Update("UPDATE t_order " +
            "SET status = #{targetStatus}, closed_time = #{closedTime}, version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status = 10")
    int casCloseOrCancel(@Param("orderNo") String orderNo,
                         @Param("targetStatus") int targetStatus,
                         @Param("closedTime") LocalDateTime closedTime);

    /**
     * CAS transition: UNPAID(10) -> PAID(20).
     */
    @Update("UPDATE t_order " +
            "SET status = 20, paid_time = #{paidTime}, version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status = 10")
    int casMarkPaid(@Param("orderNo") String orderNo,
                    @Param("paidTime") LocalDateTime paidTime);

    /**
     * CAS transition: PAID(20) -> ISSUED(30).
     */
    @Update("UPDATE t_order " +
            "SET status = 30, version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status = 20")
    int casMarkIssued(@Param("orderNo") String orderNo);

    /**
     * CAS transition for late payment conflict: CLOSED(50) or CANCELLED(40) -> REFUND_PENDING(60) with conflict_flag = 1.
     */
    @Update("UPDATE t_order " +
            "SET status = 60, conflict_flag = 1, paid_time = COALESCE(paid_time, #{paidTime}), " +
            "version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status IN (40, 50)")
    int casConflictToRefundPending(@Param("orderNo") String orderNo,
                                   @Param("paidTime") LocalDateTime paidTime);

    /**
     * CAS transition: REFUND_PENDING(60) -> REFUNDED(70).
     */
    @Update("UPDATE t_order " +
            "SET status = 70, version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status = 60")
    int casMarkRefundedFromPending(@Param("orderNo") String orderNo);

    /**
     * CAS transition for unilateral reversal / reconcile fix: CLOSED(50) or CANCELLED(40) -> REFUNDED(70) with conflict_flag = 1.
     */
    @Update("UPDATE t_order " +
            "SET status = 70, conflict_flag = 1, version = version + 1, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND status IN (40, 50)")
    int casMarkRefundedFromClosedOrCancelled(@Param("orderNo") String orderNo);

    /**
     * Fallback timeout scanner hitting idx_status_expire (status, expire_time).
     */
    @Select("SELECT * FROM t_order WHERE status = 10 AND expire_time <= #{now} ORDER BY expire_time ASC LIMIT #{limit}")
    List<OrderEntity> selectExpiredUnpaidOrders(@Param("now") LocalDateTime now,
                                                @Param("limit") int limit);
}
