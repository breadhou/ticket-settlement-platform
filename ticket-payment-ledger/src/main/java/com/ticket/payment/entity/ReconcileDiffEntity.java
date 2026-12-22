package com.ticket.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Financial reconciliation diff & self-heal record mapped to db_ticket_payment.t_reconcile_diff.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_reconcile_diff")
public class ReconcileDiffEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String batchNo;
    private String payNo;
    private String orderNo;
    private String diffType;
    private Long channelAmountFen;
    private Long localAmountFen;
    private Integer handleStatus;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
