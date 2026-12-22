package com.ticket.inventory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_ticket_stock_bucket")
public class TicketStockBucketEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tierId;
    private Integer bucketNo;
    private Integer initStock;
    private Integer availableStock;
    private Integer frozenStock;
    private Integer soldStock;
    private Integer version;
    private LocalDateTime updatedAt;
}
