package com.ticket.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Mapped to db_ticket_user.t_ticket_holder.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_ticket_holder")
public class TicketHolderEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long holderId;
    private Long userId;
    private String realName;
    private String idCardMask;
    private String idCardHash;
    /**
     * 0: active, 1: deleted.
     */
    private Integer isDeleted;
    private LocalDateTime createdAt;
}
