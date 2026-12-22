# 03 - Redis Cluster Hash Tag、Lua 原子脚本与 RocketMQ 消息契约 (Single Source of Truth)

> **版本**: `1.0.0-SNAPSHOT`  
> **规范状态**: FROZEN（第二阶段 5 个微服务必须统一引用 `ticket-common-redis` 与 `ticket-common-mq`）  
> **权威代码实现**: `com.ticket.common.redis.*`、`com.ticket.common.mq.*`

---

## 1. Redis Key 模板与 Cluster Hash Tag 契约

对应工具类：`com.ticket.common.redis.key.RedisKeyBuilder`

| 用途 | Key 模板 | `RedisKeyBuilder` 方法 | 数据类型 | 建议 TTL | Cluster Slot 说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 演出静态详情二级缓存 | `event:detail:{eventId}` | `eventDetailKey(eventId)` | String (JSON / `"NULL"`) | 10min ± 120s（空值 60s） | 按 `{eventId}` 分布 |
| 演出缓存击穿互斥锁 | `lock:event:{eventId}` | `eventLockKey(eventId)` | String / Redisson Lock | 10s | 与详情同 `{eventId}` Slot |
| 请求防重 + 单人限购 | `limit:{eventId_userId}` | `limitKey(eventId, userId)` | Hash (`idempotencyKey -> buyCount`) | 24h (`86400s`) | 按 `{eventId_userId}` 同 Slot |
| 分桶实时可售库存 | `stock:{tierId_bucketNo}` | `stockKey(tierId, bucketNo)` | String (Int) | 活动结束 + 24h | **`{tierId_bucketNo}`** 使 16 个分桶打散至不同分片 |
| 预扣凭证（回查与幂等回补） | `resv:{tierId_bucketNo}:{orderNo}` | `reservationKey(tierId, bucketNo, orderNo)` | Hash (`count`, `userId`, `status`) | 24h (`86400s`) | 与对应分桶共享 **`{tierId_bucketNo}`** Hash Tag，保证同 Slot 绝不触发 `CROSSSLOT` |
| 一次性抢票防刷令牌 | `grab:token:{eventId}:{userId}` | `grabTokenKey(eventId, userId)` | String (`token`) | 30s | 按 `{eventId}` 分布 |
| 票档分桶模式标记（尾票归并） | `stock:mode:{tierId}` | `tierBucketModeKey(tierId)` | String (`MULTI` / `MERGED`) | 活动结束 + 24h | 当归并至 0 号桶时置为 `MERGED` |

> **重要说明**：在 `RedisKeyBuilder` 中，`{eventId}`、`{eventId_userId}`、`{tierId_bucketNo}` 的花括号均为 **字面量 Hash Tag**（例如 `stock:{2001_7}` 与 `resv:{2001_7}:ORD123`），确保 Redis Cluster 仅对花括号内部子串做 CRC16 哈希，从而保证 `stock:{2001_7}` 与 `resv:{2001_7}:ORD123` 永远落在同一个 Hash Slot！

### 1.1 Redis Cluster 安全多桶读取规范（修复 `BUG-06`）
1. **跨槽 `MGET` / `multiGet` 禁令**：由于 16 个分桶 `stock:{tierId_0}` .. `stock:{tierId_15}` 刻意使用了不同的 `{tierId_bucketNo}` Hash Tag 以打散写热点，**严禁在任何服务中对多个分桶 Key 调用 `opsForValue().multiGet(...)` 或原生 `MGET`**，否则在 Redis Cluster 部署下必触发 `CROSSSLOT Keys in request don't hash to the same slot` 错误。
2. **统一公共读取入口**：读取多桶余量（余票快照、剩余总库存、尾票归并检测）必须统一调用 `TicketRedisLuaExecutor.getBucketStocks(long tierId, int bucketCount)` 或 `TicketRedisLuaExecutor.sumBucketStocks(long tierId, int bucketCount)`（内部逐桶单 Key `GET`，100% 兼容单机与 Redis Cluster）。

### 1.2 尾票归并与在途 `FREEZE` 竞态兜底规范（修复 `BUG-07`）
1. **在途 `FREEZE` 落库回退 0 号桶**：当票档已进入尾票归并模式（`stock:mode:{tierId} == MERGED`）后，若在途 `TOPIC_STOCK_DEDUCT_DB` (`FREEZE`) 到达时原分桶 `bucketNo != 0` 的 DB `available_stock < ticketCount`（已被尾票归并移入 `0` 号主桶），消费端必须在同一事务内**回退扣减 `0` 号桶**（`actualBucketNo = 0`），并将实际扣减的 `actualBucketNo` 持久化记录于 `t_stock_log(order_no, op_type=FREEZE).bucket_no`。
2. **`ROLLBACK` / `CONFIRM` 精准溯源桶号**：消费 `TOPIC_ORDER_CLOSED` (`ROLLBACK`) 与 `TOPIC_ORDER_ISSUED` (`CONFIRM`) 执行 DB 分桶变更时，必须优先查询该订单的 `t_stock_log(order_no, op_type=FREEZE).bucket_no` 作为目标 DB 分桶号（若不存在再降级使用消息体 `bucketNo`），确保 `frozen_stock` 归还或核销与实际锁定桶 100% 一致、绝不出现 `frozen_stock` 扣减不足或跨桶错账。
3. **归并态持续清扫退回残余库存**：即使 `stock:mode:{tierId}` 已置为 `MERGED`，尾票归并定时任务仍须持续巡检 `1 .. bucketCount-1` 号非 0 分桶；一旦发现因超时关单/用户取消回补到非 0 桶的 `available_stock > 0`（含 Redis 与 DB），立即再次归并回 `0` 号主桶，杜绝归并后退票形成“幽灵尾票”。

---

## 2. 四大核心 Lua 脚本契约 (`ticket-common-redis/src/main/resources/lua/`)

统一通过 `com.ticket.common.redis.lua.TicketRedisLuaExecutor` 调用。

### 2.1 `limit_reserve.lua` — 请求防重 + 用户限购额度原子预占
- **KEYS**:
  - `KEYS[1]`: `limit:{eventId_userId}`
- **ARGV**:
  - `ARGV[1]`: `idempotencyKey`（来自 `X-Idempotency-Key` 或 `orderNo`）
  - `ARGV[2]`: `buyCount`（本次购买张数，正整数）
  - `ARGV[3]`: `maxLimit`（单用户单场限购上限，如 `2`）
  - `ARGV[4]`: `ttlSeconds`（默认 `86400`）
- **返回值 (`Long` -> `LimitReserveResult`)**:
  - `1` (`SUCCESS`): 预占限购额度成功
  - `-1` (`DUPLICATE_REQUEST`): `idempotencyKey` 已存在（重复提交）
  - `-2` (`LIMIT_EXCEEDED`): 累计购票张数超出 `maxLimit`

### 2.2 `limit_release.lua` — 售罄/关单释放用户限购预占额度
- **KEYS**:
  - `KEYS[1]`: `limit:{eventId_userId}`
- **ARGV**:
  - `ARGV[1]`: `idempotencyKey`
- **返回值 (`Long`)**:
  - `1`: 成功移除本次预占记录
  - `0`: 记录已不存在（幂等）

### 2.3 `bucket_deduct.lua` — 单分桶原子预扣 + 写预扣凭证
- **KEYS**:
  - `KEYS[1]`: `stock:{tierId_bucketNo}`
  - `KEYS[2]`: `resv:{tierId_bucketNo}:{orderNo}`
- **ARGV**:
  - `ARGV[1]`: `buyCount`
  - `ARGV[2]`: `userId`
  - `ARGV[3]`: `ttlSeconds`（默认 `86400`）
- **返回值 (`Long` -> `BucketDeductResult`)**:
  - `1` (`SUCCESS`): 预扣成功（或凭证已存在幂等返回 `1`）
  - `0` (`INSUFFICIENT_STOCK`): 当前分桶余量不足，调用方继续环形探测下一分桶（最多 `K = 3` 次）
  - `-1` (`NOT_WARMED_UP`): Redis 库存 Key 不存在（未预热）
- **凭证 Hash 字段**：`count` = `buyCount`, `userId` = `userId`, `status` = `'RESERVED'`。RocketMQ Broker 事务回查 `checkLocalTransaction` 只需检查 `EXISTS resv:{tierId_bucketNo}:{orderNo}` 即可 100% 裁决 `COMMIT` 或 `ROLLBACK`。

### 2.4 `bucket_rollback.lua` — 关单/取消幂等回补分桶库存
- **KEYS**:
  - `KEYS[1]`: `stock:{tierId_bucketNo}`
  - `KEYS[2]`: `resv:{tierId_bucketNo}:{orderNo}`
- **ARGV**: 无
- **返回值 (`Long`)**:
  - `1`: 回补成功（`status` 从 `RESERVED` 改为 `RELEASED` 且 `INCRBY stock count`）或已为 `RELEASED` 幂等跳过
  - `0`: 无预扣凭证，无需回补

---

## 3. 九大 RocketMQ Topic、消费者组与 Payload 契约

常量类：`com.ticket.common.mq.constants.MqTopicConstants`  
消息 DTO 包：`com.ticket.common.mq.event.*`

### 3.1 Topic 与消费者组总表

| # | Topic 常量名 & 字符串值 | 消息类型 | 生产者 | 消费者组常量名 & 字符串值 | Payload 类名 |
| :-: | :--- | :--- | :--- | :--- | :--- |
| 1 | `TOPIC_CACHE_INVALIDATE` | 广播 (`BROADCASTING`) | `ticket-inventory` | `CG_INVENTORY_CACHE_INVALIDATE` (`cg-inventory-cache-invalidate`) | `CacheInvalidateEvent` |
| 2 | `TOPIC_ORDER_CREATE` | **事务消息** (`Transaction`) | `ticket-order` | `CG_ORDER_CREATE` (`cg-order-create`) | `OrderCreateTxEvent` |
| 3 | `TOPIC_STOCK_DEDUCT_DB` | Outbox 可靠普通消息 | `ticket-order` | `CG_INVENTORY_STOCK_DEDUCT` (`cg-inventory-stock-deduct`) | `StockDeductDbEvent` |
| 4 | `TOPIC_ORDER_DELAY_CLOSE` | **定时延时消息** (15min) | `ticket-order` | `CG_ORDER_DELAY_CLOSE` (`cg-order-delay-close`) | `OrderDelayCloseEvent` |
| 5 | `TOPIC_ORDER_CLOSED` | Outbox 可靠普通消息 | `ticket-order` | `CG_INVENTORY_ORDER_CLOSED` (`cg-inventory-order-closed`)<br>`CG_PAYMENT_ORDER_CLOSED` (`cg-payment-order-closed`) | `OrderClosedEvent` |
| 6 | `TOPIC_PAYMENT_SUCCESS` | Outbox 可靠普通消息 | `ticket-payment-ledger` | `CG_ORDER_PAYMENT_SUCCESS` (`cg-order-payment-success`) | `PaymentSuccessEvent` |
| 7 | `TOPIC_ORDER_ISSUED` | Outbox 可靠普通消息 | `ticket-order` | `CG_INVENTORY_ORDER_ISSUED` (`cg-inventory-order-issued`)<br>`CG_USER_ORDER_ISSUED` (`cg-user-order-issued`) | `OrderIssuedEvent` |
| 8 | `TOPIC_AUTO_REFUND` | Outbox 可靠普通消息 | `ticket-order` | `CG_PAYMENT_AUTO_REFUND` (`cg-payment-auto-refund`) | `AutoRefundEvent` |
| 9 | `TOPIC_REFUND_SUCCESS` | Outbox 可靠普通消息 | `ticket-payment-ledger` | `CG_ORDER_REFUND_SUCCESS` (`cg-order-refund-success`)<br>`CG_USER_REFUND_SUCCESS` (`cg-user-refund-success`) | `RefundSuccessEvent` |

### 3.2 各事件 JSON Payload 字段契约（所有事件均携带 `traceId`）

1. **`CacheInvalidateEvent`** (`TOPIC_CACHE_INVALIDATE`)
   - `eventId` (`Long`), `reason` (`String`), `traceId` (`String`), `timestamp` (`Long`)
2. **`OrderCreateTxEvent`** (`TOPIC_ORDER_CREATE`)
   - `orderNo` (`String`), `idempotencyKey` (`String`), `userId` (`Long`), `eventId` (`Long`), `tierId` (`Long`), `bucketNo` (`Integer`), `ticketCount` (`Integer`), `unitPriceFen` (`Long`), `totalAmountFen` (`Long`), `holders` (`List<OrderHolderSnapshot>`: `holderId`, `realName`, `idCardHash`), `traceId` (`String`), `createdAtEpochMs` (`Long`)
3. **`StockDeductDbEvent`** (`TOPIC_STOCK_DEDUCT_DB`)
   - `orderNo` (`String`), `tierId` (`Long`), `bucketNo` (`Integer`), `ticketCount` (`Integer`), `traceId` (`String`)
4. **`OrderDelayCloseEvent`** (`TOPIC_ORDER_DELAY_CLOSE`)
   - `orderNo` (`String`), `userId` (`Long`), `eventId` (`Long`), `tierId` (`Long`), `bucketNo` (`Integer`), `ticketCount` (`Integer`), `traceId` (`String`)
5. **`OrderClosedEvent`** (`TOPIC_ORDER_CLOSED`)
   - `orderNo` (`String`), `idempotencyKey` (`String`), `userId` (`Long`), `eventId` (`Long`), `tierId` (`Long`), `bucketNo` (`Integer`), `ticketCount` (`Integer`), `closeReason` (`String`: `TIMEOUT_CLOSE` / `USER_CANCEL`), `traceId` (`String`)
6. **`PaymentSuccessEvent`** (`TOPIC_PAYMENT_SUCCESS`)
   - `payNo` (`String`), `orderNo` (`String`), `userId` (`Long`), `channelTradeNo` (`String`), `amountFen` (`Long`), `paidAtEpochMs` (`Long`), `traceId` (`String`)
7. **`OrderIssuedEvent`** (`TOPIC_ORDER_ISSUED`)
   - `orderNo` (`String`), `userId` (`Long`), `eventId` (`Long`), `tierId` (`Long`), `bucketNo` (`Integer`), `ticketCount` (`Integer`), `ticketCodes` (`List<String>`), `traceId` (`String`)
8. **`AutoRefundEvent`** (`TOPIC_AUTO_REFUND`)
   - `orderNo` (`String`), `payNo` (`String`, 可选), `userId` (`Long`), `refundAmountFen` (`Long`), `refundReason` (`String`: `LATE_PAY_CONFLICT` / `USER_APPLY` / `RECONCILE_FIX`), `traceId` (`String`)
9. **`RefundSuccessEvent`** (`TOPIC_REFUND_SUCCESS`)
   - `refundNo` (`String`), `payNo` (`String`), `orderNo` (`String`), `userId` (`Long`), `refundAmountFen` (`Long`), `refundReason` (`String`: `LATE_PAY_CONFLICT` / `RECONCILE_FIX` / `USER_APPLY`), `channelRefundNo` (`String`), `refundedAtEpochMs` (`Long`), `traceId` (`String`)

---

## 4. Outbox 与消费幂等契约

1. **Outbox 结构**：使用 `com.ticket.common.mq.outbox.OutboxMessageDTO` 与各库 `t_outbox_message` 对齐；业务状态更新与写入 `t_outbox_message` 必须在同一个 `@Transactional` 数据库事务中提交。
2. **消费幂等键格式**：写入各库 `t_mq_consume_log` 时，统一采用 `idempotent_key = "<BIZ_TYPE>:<ORDER_OR_PAY_NO>"`（如 `STOCK_DEDUCT:ORD123`、`ORDER_CLOSED:ORD123`、`PAY_SUCCESS:PAY456`），依赖 `UNIQUE KEY uk_group_idem (consumer_group, idempotent_key)` 保证精确一次副作用。
3. **TraceID 传递**：发送端通过 `TraceIdMqHelper.currentTraceIdOrGenerate()` 写入消息体 `traceId` 字段与 RocketMQ Header `X_TRACE_ID`；消费端通过 `TraceIdMqHelper.runWithTraceId(event.getTraceId(), () -> ...)` 还原并清理 MDC。
