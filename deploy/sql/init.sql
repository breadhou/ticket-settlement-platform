-- ============================================================================
-- 高并发票务交易与清结算微服务平台 - 四库物理隔离初始化脚本 (MySQL 8.0)
-- 编码: utf8mb4 / utf8mb4_unicode_ci | 存储引擎: InnoDB | 金额单位: BIGINT (分)
-- 包含库:
--   1. db_ticket_user       (用户与实名观演人服务)
--   2. db_ticket_inventory  (演出与库存分桶服务)
--   3. db_ticket_order      (交易订单服务)
--   4. db_ticket_payment    (支付、复式账务与离线对账服务)
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+08:00';

-- ----------------------------------------------------------------------------
-- 0. 创建四个独立数据库并授权
-- ----------------------------------------------------------------------------
CREATE DATABASE IF NOT EXISTS `db_ticket_user`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS `db_ticket_inventory`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS `db_ticket_order`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS `db_ticket_payment`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

-- 独立业务账号授权（root 账号仍可用于本地开发调试）
CREATE USER IF NOT EXISTS 'ticket_app'@'%' IDENTIFIED BY 'ticket123456';
GRANT ALL PRIVILEGES ON `db_ticket_user`.*      TO 'ticket_app'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_inventory`.* TO 'ticket_app'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_order`.*     TO 'ticket_app'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_payment`.*   TO 'ticket_app'@'%';

GRANT ALL PRIVILEGES ON `db_ticket_user`.*      TO 'root'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_inventory`.* TO 'root'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_order`.*     TO 'root'@'%';
GRANT ALL PRIVILEGES ON `db_ticket_payment`.*   TO 'root'@'%';
FLUSH PRIVILEGES;

-- ============================================================================
-- 1. db_ticket_user (用户与实名观演人库)
-- ============================================================================
USE `db_ticket_user`;

CREATE TABLE IF NOT EXISTS `t_user` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `user_id`         BIGINT UNSIGNED NOT NULL COMMENT '全局用户业务ID',
    `phone`           VARCHAR(20)     NOT NULL COMMENT '手机号',
    `password_hash`   VARCHAR(128)    NOT NULL COMMENT 'BCrypt密码哈希',
    `nickname`        VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '用户昵称',
    `status`          TINYINT         NOT NULL DEFAULT 1 COMMENT '1:正常 0:风控封禁',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_id` (`user_id`),
    UNIQUE KEY `uk_phone` (`phone`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户主表';

CREATE TABLE IF NOT EXISTS `t_ticket_holder` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `holder_id`       BIGINT UNSIGNED NOT NULL COMMENT '观演人业务ID',
    `user_id`         BIGINT UNSIGNED NOT NULL COMMENT '归属用户ID',
    `real_name`       VARCHAR(64)     NOT NULL COMMENT '真实姓名',
    `id_card_mask`    VARCHAR(32)     NOT NULL COMMENT '脱敏身份证号(如 310***********1234)',
    `id_card_hash`    CHAR(64)        NOT NULL COMMENT 'SHA-256(身份证号+盐), 用于全局唯一实名限购校验',
    `is_deleted`      TINYINT         NOT NULL DEFAULT 0 COMMENT '逻辑删除标记 0:未删除 1:已删除',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_holder_id` (`holder_id`),
    UNIQUE KEY `uk_user_idcard` (`user_id`, `id_card_hash`),
    KEY `idx_idcard_hash` (`id_card_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='实名观演人表';

CREATE TABLE IF NOT EXISTS `t_mq_consume_log` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `consumer_group`  VARCHAR(64)     NOT NULL COMMENT '消费者组名',
    `idempotent_key`  VARCHAR(128)    NOT NULL COMMENT '业务幂等键(如 bizType + orderNo)',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT 'Broker消息ID',
    `consume_status`  TINYINT         NOT NULL DEFAULT 1 COMMENT '0:处理中 1:消费成功',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_idem` (`consumer_group`, `idempotent_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MQ消费幂等防重表';

-- ----------------------------------------------------------------------------
-- 种子数据: 测试用户与实名观演人 (演示登录密码均为: secret)
-- id_card_hash 计算规则: SHA-256(idCard + 'ticket-salt-2026')
-- ----------------------------------------------------------------------------
INSERT IGNORE INTO `t_user` (`user_id`, `phone`, `password_hash`, `nickname`, `status`) VALUES
    (10001, '13800000001', '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e', '演示用户A', 1),
    (10002, '13800000002', '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e', '演示用户B', 1),
    (10003, '13800000003', '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e', '演示用户C', 1),
    (10004, '13800000004', '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e', '演示用户D', 1),
    (10005, '13800000005', '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e', '演示用户E', 1);

INSERT IGNORE INTO `t_ticket_holder` (`holder_id`, `user_id`, `real_name`, `id_card_mask`, `id_card_hash`, `is_deleted`) VALUES
    (50001, 10001, '张三', '310***********1234', '62a6eb83a0e14dc3f4b211d617f3d92fc7554db835c757aa9f4b3939c6556928', 0),
    (50002, 10001, '李四', '310***********2345', '4625f73947710aaca8af50178d9e2fc18782daca62b19a3a8b8eddaefeb487a3', 0),
    (50003, 10002, '王五', '110***********3456', '31d74ab315e22e22aaf293feeb3d63ab0336c8ef72091abe7287cb94765d1ceb', 0),
    (50004, 10003, '赵六', '440***********4567', 'e2554970db1d03ffb8de0492a11b0ea32d353b568d5c44e165a931a8e08e835e', 0),
    (50005, 10004, '钱七', '330***********5678', '9eba517cfd15e53f7d504773aab2911226a47119c83b899e5284724e07a861da', 0),
    (50006, 10005, '孙八', '510***********6789', 'ebd5dead8d1b8bdc8368a4c1f276d9596372c71f0ec25688df387322b22cf2b7', 0);

-- ============================================================================
-- 2. db_ticket_inventory (演出与库存分桶库)
-- ============================================================================
USE `db_ticket_inventory`;

CREATE TABLE IF NOT EXISTS `t_event` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `event_id`        BIGINT UNSIGNED NOT NULL COMMENT '演出场次ID',
    `title`           VARCHAR(128)    NOT NULL COMMENT '演出名称',
    `venue`           VARCHAR(128)    NOT NULL COMMENT '场馆名称',
    `city`            VARCHAR(32)     NOT NULL COMMENT '城市',
    `show_time`       DATETIME        NOT NULL COMMENT '开演时间',
    `sale_start_time` DATETIME        NOT NULL COMMENT '开票抢购开始时间',
    `sale_end_time`   DATETIME        NOT NULL COMMENT '停售时间',
    `per_user_limit`  INT             NOT NULL DEFAULT 2 COMMENT '单用户每场限购张数',
    `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0:草稿 1:待开票(已预热) 2:售票中 3:已结束',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_event_id` (`event_id`),
    KEY `idx_city_status_time` (`city`, `status`, `show_time`),
    CONSTRAINT `chk_event_limit_positive` CHECK (`per_user_limit` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='演出场次主表';

CREATE TABLE IF NOT EXISTS `t_ticket_tier` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `tier_id`         BIGINT UNSIGNED NOT NULL COMMENT '票档ID',
    `event_id`        BIGINT UNSIGNED NOT NULL COMMENT '所属演出ID',
    `tier_name`       VARCHAR(64)     NOT NULL COMMENT '票档名称(如 看台380 / 内场1280)',
    `price_fen`       BIGINT          NOT NULL COMMENT '单价(单位:分)',
    `total_stock`     INT             NOT NULL COMMENT '总票数',
    `bucket_count`    INT             NOT NULL DEFAULT 16 COMMENT '库存分桶数量(默认16桶)',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tier_id` (`tier_id`),
    KEY `idx_event_id` (`event_id`),
    CONSTRAINT `chk_tier_valid` CHECK (`price_fen` >= 0 AND `total_stock` >= 0 AND `bucket_count` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='演出票档定义表';

CREATE TABLE IF NOT EXISTS `t_ticket_stock_bucket` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `tier_id`         BIGINT UNSIGNED NOT NULL COMMENT '票档ID',
    `bucket_no`       INT             NOT NULL COMMENT '分桶编号 0 .. bucket_count-1',
    `init_stock`      INT             NOT NULL COMMENT '该桶初始分配库存',
    `available_stock` INT             NOT NULL COMMENT '当前可售库存(防超卖约束 >= 0)',
    `frozen_stock`    INT             NOT NULL DEFAULT 0 COMMENT '已下单待支付锁定库存',
    `sold_stock`      INT             NOT NULL DEFAULT 0 COMMENT '已支付核销库存',
    `version`         INT             NOT NULL DEFAULT 0 COMMENT '版本号',
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tier_bucket` (`tier_id`, `bucket_no`),
    CONSTRAINT `chk_stock_non_negative` CHECK (`available_stock` >= 0 AND `frozen_stock` >= 0 AND `sold_stock` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='票档库存分桶表';

CREATE TABLE IF NOT EXISTS `t_stock_log` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `order_no`        VARCHAR(32)     NOT NULL COMMENT '关联订单号',
    `tier_id`         BIGINT UNSIGNED NOT NULL COMMENT '票档ID',
    `bucket_no`       INT             NOT NULL COMMENT '操作的分桶编号',
    `op_type`         TINYINT         NOT NULL COMMENT '1:预扣锁定(FREEZE) 2:关单回补(ROLLBACK) 3:支付核销(CONFIRM)',
    `change_count`    INT             NOT NULL COMMENT '变更张数',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_op` (`order_no`, `op_type`),
    KEY `idx_tier_created` (`tier_id`, `created_at`),
    CONSTRAINT `chk_stock_log_count` CHECK (`change_count` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='库存变更幂等流水表';

CREATE TABLE IF NOT EXISTS `t_outbox_message` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT '全局唯一消息ID(UUID/Snowflake)',
    `biz_type`        VARCHAR(32)     NOT NULL COMMENT '业务类型: CACHE_INVALIDATE / STOCK_RESULT',
    `biz_key`         VARCHAR(64)     NOT NULL COMMENT '业务主键(如 event_id / order_no)',
    `topic`           VARCHAR(64)     NOT NULL COMMENT 'RocketMQ Topic',
    `tag`             VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'RocketMQ Tag',
    `payload`         JSON            NOT NULL COMMENT '消息体JSON',
    `trace_id`        VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '全链路TraceID透传',
    `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0:待发送 1:已发送 2:超过最大重试死信',
    `retry_count`     INT             NOT NULL DEFAULT 0 COMMENT '当前重试次数',
    `next_retry_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次指数退避重试时间',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_msg_id` (`msg_id`),
    KEY `idx_status_retry` (`status`, `next_retry_time`),
    KEY `idx_biz_key` (`biz_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='本地事务消息表';

CREATE TABLE IF NOT EXISTS `t_mq_consume_log` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `consumer_group`  VARCHAR(64)     NOT NULL COMMENT '消费者组名',
    `idempotent_key`  VARCHAR(128)    NOT NULL COMMENT '业务幂等键(如 bizType + orderNo)',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT 'Broker消息ID',
    `consume_status`  TINYINT         NOT NULL DEFAULT 1 COMMENT '0:处理中 1:消费成功',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_idem` (`consumer_group`, `idempotent_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MQ消费幂等防重表';

-- ----------------------------------------------------------------------------
-- 种子数据: 热门演唱会场次 (event_id=1001, 单人限购2张) + 2个票档 + 16分桶库存
-- ----------------------------------------------------------------------------
INSERT IGNORE INTO `t_event` (
    `event_id`, `title`, `venue`, `city`,
    `show_time`, `sale_start_time`, `sale_end_time`,
    `per_user_limit`, `status`
) VALUES (
    1001,
    '2026 星海巡回演唱会 · 上海站',
    '梅赛德斯-奔驰文化中心',
    '上海',
    DATE_ADD(NOW(), INTERVAL 60 DAY),
    DATE_SUB(NOW(), INTERVAL 1 HOUR),
    DATE_ADD(NOW(), INTERVAL 30 DAY),
    2,
    2
);

INSERT IGNORE INTO `t_ticket_tier` (
    `tier_id`, `event_id`, `tier_name`, `price_fen`, `total_stock`, `bucket_count`
) VALUES
    (2001, 1001, '看台380',  38000,  1600, 16),
    (2002, 1001, '内场1280', 128000, 320,  16);

-- 票档 2001 (看台380): 1600 张 -> 16 桶, 每桶 100 张 (bucket_no 0..15)
INSERT IGNORE INTO `t_ticket_stock_bucket` (
    `tier_id`, `bucket_no`, `init_stock`, `available_stock`, `frozen_stock`, `sold_stock`, `version`
) VALUES
    (2001, 0,  100, 100, 0, 0, 0),
    (2001, 1,  100, 100, 0, 0, 0),
    (2001, 2,  100, 100, 0, 0, 0),
    (2001, 3,  100, 100, 0, 0, 0),
    (2001, 4,  100, 100, 0, 0, 0),
    (2001, 5,  100, 100, 0, 0, 0),
    (2001, 6,  100, 100, 0, 0, 0),
    (2001, 7,  100, 100, 0, 0, 0),
    (2001, 8,  100, 100, 0, 0, 0),
    (2001, 9,  100, 100, 0, 0, 0),
    (2001, 10, 100, 100, 0, 0, 0),
    (2001, 11, 100, 100, 0, 0, 0),
    (2001, 12, 100, 100, 0, 0, 0),
    (2001, 13, 100, 100, 0, 0, 0),
    (2001, 14, 100, 100, 0, 0, 0),
    (2001, 15, 100, 100, 0, 0, 0);

-- 票档 2002 (内场1280): 320 张 -> 16 桶, 每桶 20 张 (bucket_no 0..15)
INSERT IGNORE INTO `t_ticket_stock_bucket` (
    `tier_id`, `bucket_no`, `init_stock`, `available_stock`, `frozen_stock`, `sold_stock`, `version`
) VALUES
    (2002, 0,  20, 20, 0, 0, 0),
    (2002, 1,  20, 20, 0, 0, 0),
    (2002, 2,  20, 20, 0, 0, 0),
    (2002, 3,  20, 20, 0, 0, 0),
    (2002, 4,  20, 20, 0, 0, 0),
    (2002, 5,  20, 20, 0, 0, 0),
    (2002, 6,  20, 20, 0, 0, 0),
    (2002, 7,  20, 20, 0, 0, 0),
    (2002, 8,  20, 20, 0, 0, 0),
    (2002, 9,  20, 20, 0, 0, 0),
    (2002, 10, 20, 20, 0, 0, 0),
    (2002, 11, 20, 20, 0, 0, 0),
    (2002, 12, 20, 20, 0, 0, 0),
    (2002, 13, 20, 20, 0, 0, 0),
    (2002, 14, 20, 20, 0, 0, 0),
    (2002, 15, 20, 20, 0, 0, 0);

-- ============================================================================
-- 3. db_ticket_order (交易订单库)
-- ============================================================================
USE `db_ticket_order`;

CREATE TABLE IF NOT EXISTS `t_order` (
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `order_no`         VARCHAR(32)     NOT NULL COMMENT '全局唯一订单号(Snowflake)',
    `user_id`          BIGINT UNSIGNED NOT NULL COMMENT '下单用户ID',
    `event_id`         BIGINT UNSIGNED NOT NULL COMMENT '演出场次ID',
    `tier_id`          BIGINT UNSIGNED NOT NULL COMMENT '票档ID',
    `bucket_no`        INT             NOT NULL COMMENT 'Redis预扣命中的分桶编号(关单回补精准原桶归还)',
    `ticket_count`     INT             NOT NULL COMMENT '购票张数',
    `unit_price_fen`   BIGINT          NOT NULL COMMENT '票面单价(分)',
    `total_amount_fen` BIGINT          NOT NULL COMMENT '订单应付总金额(分)',
    `status`           TINYINT         NOT NULL DEFAULT 10 COMMENT '10:UNPAID 20:PAID 30:ISSUED 40:CANCELLED 50:CLOSED 60:REFUND_PENDING 70:REFUNDED',
    `conflict_flag`    TINYINT         NOT NULL DEFAULT 0 COMMENT '0:正常 1:关单后延迟支付冲突单',
    `expire_time`      DATETIME        NOT NULL COMMENT '支付截止过期时间(created_at + 15min)',
    `paid_time`        DATETIME        NULL COMMENT '支付完成时间',
    `closed_time`      DATETIME        NULL COMMENT '关单/取消时间',
    `version`          INT             NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `created_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    KEY `idx_user_created` (`user_id`, `created_at` DESC),
    KEY `idx_status_expire` (`status`, `expire_time`) COMMENT '定时扫表兜底超时未关订单',
    CONSTRAINT `chk_order_positive` CHECK (`ticket_count` > 0 AND `unit_price_fen` >= 0 AND `total_amount_fen` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='交易订单主表';

CREATE TABLE IF NOT EXISTS `t_order_item` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `order_no`        VARCHAR(32)     NOT NULL COMMENT '订单号',
    `event_id`        BIGINT UNSIGNED NOT NULL COMMENT '演出场次ID',
    `holder_id`       BIGINT UNSIGNED NOT NULL COMMENT '观演人ID',
    `holder_name`     VARCHAR(64)     NOT NULL COMMENT '观演人姓名快照',
    `id_card_hash`    CHAR(64)        NOT NULL COMMENT '身份证哈希(同一场演出同一身份证防重购票)',
    `ticket_code`     VARCHAR(64)     NULL COMMENT '出票后生成的核销电子票码',
    `item_status`     TINYINT         NOT NULL DEFAULT 10 COMMENT '10:待出票 20:已出票 30:已作废/退票',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_order_no` (`order_no`),
    KEY `idx_event_idcard` (`event_id`, `id_card_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单实名观演人明细与票码表';

CREATE TABLE IF NOT EXISTS `t_outbox_message` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT '全局唯一消息ID(UUID/Snowflake)',
    `biz_type`        VARCHAR(32)     NOT NULL COMMENT '业务类型: STOCK_DEDUCT_DB / ORDER_CLOSED / ORDER_ISSUED / AUTO_REFUND',
    `biz_key`         VARCHAR(64)     NOT NULL COMMENT '业务主键(如 order_no)',
    `topic`           VARCHAR(64)     NOT NULL COMMENT 'RocketMQ Topic',
    `tag`             VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'RocketMQ Tag',
    `payload`         JSON            NOT NULL COMMENT '消息体JSON',
    `trace_id`        VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '全链路TraceID透传',
    `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0:待发送 1:已发送 2:超过最大重试死信',
    `retry_count`     INT             NOT NULL DEFAULT 0 COMMENT '当前重试次数',
    `next_retry_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次指数退避重试时间',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_msg_id` (`msg_id`),
    KEY `idx_status_retry` (`status`, `next_retry_time`),
    KEY `idx_biz_key` (`biz_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='本地事务消息表';

CREATE TABLE IF NOT EXISTS `t_mq_consume_log` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `consumer_group`  VARCHAR(64)     NOT NULL COMMENT '消费者组名',
    `idempotent_key`  VARCHAR(128)    NOT NULL COMMENT '业务幂等键(如 bizType + orderNo)',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT 'Broker消息ID',
    `consume_status`  TINYINT         NOT NULL DEFAULT 1 COMMENT '0:处理中 1:消费成功',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_idem` (`consumer_group`, `idempotent_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MQ消费幂等防重表';

-- ============================================================================
-- 4. db_ticket_payment (支付、复式账务与离线对账库)
-- ============================================================================
USE `db_ticket_payment`;

CREATE TABLE IF NOT EXISTS `t_payment_order` (
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `pay_no`           VARCHAR(32)     NOT NULL COMMENT '平台支付单号',
    `order_no`         VARCHAR(32)     NOT NULL COMMENT '关联交易订单号',
    `user_id`          BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    `amount_fen`       BIGINT          NOT NULL COMMENT '支付金额(分)',
    `channel`          VARCHAR(16)     NOT NULL DEFAULT 'MOCK_PAY' COMMENT '支付渠道: MOCK_PAY / ALIPAY / WECHAT',
    `channel_trade_no` VARCHAR(64)     NULL COMMENT '第三方渠道流水号',
    `status`           TINYINT         NOT NULL DEFAULT 10 COMMENT '10:PAY_INIT 20:PAY_SUCCESS 30:PAY_CLOSED 40:PAY_REFUNDING 50:PAY_REFUNDED',
    `paid_at`          DATETIME        NULL COMMENT '渠道支付完成时间',
    `version`          INT             NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `created_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_pay_no` (`pay_no`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    KEY `idx_created_status` (`created_at`, `status`),
    CONSTRAINT `chk_payment_amount_positive` CHECK (`amount_fen` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='支付单表';

CREATE TABLE IF NOT EXISTS `t_refund_order` (
    `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `refund_no`         VARCHAR(32)     NOT NULL COMMENT '退款单号',
    `pay_no`            VARCHAR(32)     NOT NULL COMMENT '原支付单号',
    `order_no`          VARCHAR(32)     NOT NULL COMMENT '原交易订单号',
    `refund_amount_fen` BIGINT          NOT NULL COMMENT '退款金额(分)',
    `refund_reason`     VARCHAR(32)     NOT NULL COMMENT 'USER_APPLY / LATE_PAY_CONFLICT / RECONCILE_FIX',
    `channel_refund_no` VARCHAR(64)     NULL COMMENT '渠道退款流水号',
    `status`            TINYINT         NOT NULL DEFAULT 10 COMMENT '10:INIT 20:PROCESSING 30:SUCCESS 40:FAILED',
    `refunded_at`       DATETIME        NULL COMMENT '退款完成时间',
    `created_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_refund_no` (`refund_no`),
    UNIQUE KEY `uk_order_no` (`order_no`) COMMENT '一笔订单全额退仅允许一张有效退款单防重复退钱',
    CONSTRAINT `chk_refund_amount_positive` CHECK (`refund_amount_fen` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='退款单表';

CREATE TABLE IF NOT EXISTS `t_ledger_entry` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `voucher_no`      VARCHAR(32)     NOT NULL COMMENT '记账凭证号(同一凭证借贷总额必相等)',
    `biz_type`        VARCHAR(16)     NOT NULL COMMENT 'PAY / REFUND / SETTLE',
    `biz_no`          VARCHAR(32)     NOT NULL COMMENT '关联 pay_no 或 refund_no',
    `order_no`        VARCHAR(32)     NOT NULL COMMENT '关联订单号',
    `account_code`    VARCHAR(32)     NOT NULL COMMENT '科目: CHANNEL_RECEIVABLE(渠道应收) / PLATFORM_ESCROW(平台担保托管)',
    `direction`       CHAR(6)         NOT NULL COMMENT 'DEBIT(借) / CREDIT(贷)',
    `amount_fen`      BIGINT          NOT NULL COMMENT '发生额(分, 恒为正整数)',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_biz_acct_dir` (`biz_no`, `account_code`, `direction`),
    KEY `idx_order_no` (`order_no`),
    KEY `idx_voucher_no` (`voucher_no`),
    CONSTRAINT `chk_ledger_amount_positive` CHECK (`amount_fen` > 0),
    CONSTRAINT `chk_ledger_direction` CHECK (`direction` IN ('DEBIT', 'CREDIT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='复式记账会计分录流水表';

CREATE TABLE IF NOT EXISTS `t_mock_channel_bill` (
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `channel_trade_no` VARCHAR(64)     NOT NULL COMMENT '渠道流水号',
    `mch_biz_no`       VARCHAR(32)     NOT NULL COMMENT '商户单号(pay_no 或 refund_no)',
    `bill_type`        VARCHAR(16)     NOT NULL COMMENT 'PAY / REFUND',
    `amount_fen`       BIGINT          NOT NULL COMMENT '交易金额(分)',
    `bill_date`        DATE            NOT NULL COMMENT '账单归属日',
    `trade_time`       DATETIME        NOT NULL COMMENT '渠道交易发生时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_channel_trade` (`channel_trade_no`),
    KEY `idx_date_mch` (`bill_date`, `mch_biz_no`),
    CONSTRAINT `chk_bill_amount_positive` CHECK (`amount_fen` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='模拟第三方支付渠道原始账单表';

CREATE TABLE IF NOT EXISTS `t_reconcile_batch` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `batch_no`        VARCHAR(32)     NOT NULL COMMENT '对账批次号',
    `bill_date`       DATE            NOT NULL COMMENT '对账账单归属日',
    `total_count`     INT             NOT NULL DEFAULT 0 COMMENT '本次核对总笔数',
    `matched_count`   INT             NOT NULL DEFAULT 0 COMMENT '平账笔数',
    `diff_count`      INT             NOT NULL DEFAULT 0 COMMENT '差异笔数',
    `auto_fixed_count` INT            NOT NULL DEFAULT 0 COMMENT '自动修复笔数',
    `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0:执行中 1:已完成 2:执行失败',
    `started_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '批次开始时间',
    `finished_at`     DATETIME        NULL COMMENT '批次结束时间',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_batch_no` (`batch_no`),
    KEY `idx_bill_date_status` (`bill_date`, `status`),
    CONSTRAINT `chk_reconcile_counts_non_negative` CHECK (`total_count` >= 0 AND `matched_count` >= 0 AND `diff_count` >= 0 AND `auto_fixed_count` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资金对账批次汇总表';

CREATE TABLE IF NOT EXISTS `t_reconcile_diff` (
    `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `batch_no`           VARCHAR(32)     NOT NULL COMMENT '对账批次号',
    `pay_no`             VARCHAR(32)     NOT NULL COMMENT '支付单号',
    `order_no`           VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '关联订单号',
    `diff_type`          VARCHAR(32)     NOT NULL COMMENT 'CHANNEL_MORE(长款掉单) / CONFLICT_UNREFUNDED(关单冲突未退) / LOCAL_MORE(短款) / AMOUNT_DIFF',
    `channel_amount_fen` BIGINT          NOT NULL DEFAULT 0 COMMENT '渠道金额(分)',
    `local_amount_fen`   BIGINT          NOT NULL DEFAULT 0 COMMENT '本地金额(分)',
    `handle_status`      TINYINT         NOT NULL DEFAULT 0 COMMENT '0:待处理 1:已自动补偿修复 2:需人工介入',
    `remark`             VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '差异说明与处置备注',
    `created_at`         DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`         DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_pay_diff` (`pay_no`, `diff_type`),
    KEY `idx_batch_status` (`batch_no`, `handle_status`),
    CONSTRAINT `chk_diff_amounts_non_negative` CHECK (`channel_amount_fen` >= 0 AND `local_amount_fen` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资金对账差异与自动修复表';

CREATE TABLE IF NOT EXISTS `t_outbox_message` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT '全局唯一消息ID(UUID/Snowflake)',
    `biz_type`        VARCHAR(32)     NOT NULL COMMENT '业务类型: PAY_SUCCESS / REFUND_SUCCESS',
    `biz_key`         VARCHAR(64)     NOT NULL COMMENT '业务主键(如 order_no / pay_no)',
    `topic`           VARCHAR(64)     NOT NULL COMMENT 'RocketMQ Topic',
    `tag`             VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'RocketMQ Tag',
    `payload`         JSON            NOT NULL COMMENT '消息体JSON',
    `trace_id`        VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '全链路TraceID透传',
    `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0:待发送 1:已发送 2:超过最大重试死信',
    `retry_count`     INT             NOT NULL DEFAULT 0 COMMENT '当前重试次数',
    `next_retry_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次指数退避重试时间',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_msg_id` (`msg_id`),
    KEY `idx_status_retry` (`status`, `next_retry_time`),
    KEY `idx_biz_key` (`biz_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='本地事务消息表';

CREATE TABLE IF NOT EXISTS `t_mq_consume_log` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增物理主键',
    `consumer_group`  VARCHAR(64)     NOT NULL COMMENT '消费者组名',
    `idempotent_key`  VARCHAR(128)    NOT NULL COMMENT '业务幂等键(如 bizType + orderNo)',
    `msg_id`          VARCHAR(64)     NOT NULL COMMENT 'Broker消息ID',
    `consume_status`  TINYINT         NOT NULL DEFAULT 1 COMMENT '0:处理中 1:消费成功',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_idem` (`consumer_group`, `idempotent_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MQ消费幂等防重表';
