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
 * Immutable double-entry ledger row mapped to db_ticket_payment.t_ledger_entry.
 * Strictly append-only (INSERT only; never UPDATE or DELETE).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_ledger_entry")
public class LedgerEntryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String voucherNo;
    private String bizType;
    private String bizNo;
    private String orderNo;
    private String accountCode;
    private String direction;
    private Long amountFen;
    private LocalDateTime createdAt;
}
