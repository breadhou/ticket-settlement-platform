package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.MockChannelBillEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

/**
 * Mapper for t_mock_channel_bill (simulated third-party channel settlement ledger).
 */
@Mapper
public interface MockChannelBillMapper extends BaseMapper<MockChannelBillEntity> {

    @Select("SELECT * FROM t_mock_channel_bill WHERE channel_trade_no = #{channelTradeNo} LIMIT 1")
    MockChannelBillEntity selectByChannelTradeNo(@Param("channelTradeNo") String channelTradeNo);

    @Select("SELECT * FROM t_mock_channel_bill WHERE bill_date = #{billDate} AND bill_type = #{billType} ORDER BY id ASC")
    List<MockChannelBillEntity> selectByBillDateAndType(
            @Param("billDate") LocalDate billDate,
            @Param("billType") String billType);

    @Select("SELECT * FROM t_mock_channel_bill WHERE mch_biz_no = #{mchBizNo} AND bill_type = 'PAY' LIMIT 1")
    MockChannelBillEntity selectPayBillByMchBizNo(@Param("mchBizNo") String mchBizNo);
}
