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
@TableName("t_stock_log")
public class StockLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long tierId;
    private Integer bucketNo;
    private Integer opType;
    private Integer changeCount;
    private LocalDateTime createdAt;
}
