package com.ticket.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Simulated third-party channel settlement bill mapped to db_ticket_payment.t_mock_channel_bill.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_mock_channel_bill")
public class MockChannelBillEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String channelTradeNo;
    private String mchBizNo;
    private String billType;
    private Long amountFen;
    private LocalDate billDate;
    private LocalDateTime tradeTime;
}
