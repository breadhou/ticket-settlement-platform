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
 * Financial reconciliation batch summary mapped to db_ticket_payment.t_reconcile_batch.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_reconcile_batch")
public class ReconcileBatchEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String batchNo;
    private LocalDate billDate;
    private Integer totalCount;
    private Integer matchedCount;
    private Integer diffCount;
    private Integer autoFixedCount;
    private Integer status;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
