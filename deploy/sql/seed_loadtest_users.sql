-- ============================================================================
-- 高并发压测扩容种子数据脚本 (MySQL 8.0, 需在 init.sql 之后按需导入)
-- 用途:
--   利用 WITH RECURSIVE CTE 生成 2,000 个压测用户 (user_id=10001..12000)
--   及对应实名观演人 (holder_id 50001..50006 由 init.sql 预置, 新增 50007..52001),
--   避免默认 5 账号在抢票压测中迅速撞满单人限购 (30002 LIMIT_EXCEEDED)。
-- 统一登录密码: secret (经 Spring Security BCryptPasswordEncoder(10) 校验通过)
-- 哈希规则: LOWER(SHA2(CONCAT('310101199001', LPAD(n, 6, '0'), 'ticket-salt-2026'), 256))
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+08:00';
SET @@cte_max_recursion_depth = 5000;

USE `db_ticket_user`;

INSERT IGNORE INTO `t_user` (`user_id`, `phone`, `password_hash`, `nickname`, `status`)
WITH RECURSIVE seq(n) AS (
    SELECT 1
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 2000
)
SELECT
    10000 + n,
    CONCAT('138', LPAD(n, 8, '0')),
    '$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e',
    CONCAT('压测用户', n),
    1
FROM seq;

-- n=1..5 对应的 user_id=10001..10005 与 holder_id=50001..50006 已由 init.sql 预置;
-- 此处从 n=6 开始插入 1,995 位新观演人 (holder_id=50007..52001, 映射公式 holder_id = user_id + 40001)
INSERT IGNORE INTO `t_ticket_holder` (`holder_id`, `user_id`, `real_name`, `id_card_mask`, `id_card_hash`, `is_deleted`)
WITH RECURSIVE seq(n) AS (
    SELECT 6
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 2000
)
SELECT
    50001 + n,
    10000 + n,
    CONCAT('压测观演人', n),
    CONCAT('310***********', RIGHT(LPAD(n, 6, '0'), 4)),
    LOWER(SHA2(CONCAT('310101199001', LPAD(n, 6, '0'), 'ticket-salt-2026'), 256)),
    0
FROM seq;
