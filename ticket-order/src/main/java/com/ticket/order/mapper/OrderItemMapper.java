package com.ticket.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.entity.OrderItemEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * Mapper for db_ticket_order.t_order_item.
 */
@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItemEntity> {

    @Select("SELECT * FROM t_order_item WHERE order_no = #{orderNo} ORDER BY id ASC")
    List<OrderItemEntity> selectByOrderNo(@Param("orderNo") String orderNo);

    @Update("UPDATE t_order_item SET ticket_code = #{ticketCode}, item_status = #{itemStatus} WHERE id = #{id}")
    int updateTicketCodeAndStatus(@Param("id") Long id,
                                  @Param("ticketCode") String ticketCode,
                                  @Param("itemStatus") int itemStatus);

    @Update("UPDATE t_order_item SET item_status = #{itemStatus} WHERE order_no = #{orderNo}")
    int updateStatusByOrderNo(@Param("orderNo") String orderNo,
                              @Param("itemStatus") int itemStatus);
}
