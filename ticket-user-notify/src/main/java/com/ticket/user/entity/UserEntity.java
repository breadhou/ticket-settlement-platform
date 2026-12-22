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
 * Mapped to db_ticket_user.t_user.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_user")
public class UserEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String phone;
    private String passwordHash;
    private String nickname;
    /**
     * 1: normal, 0: banned by risk control.
     */
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
