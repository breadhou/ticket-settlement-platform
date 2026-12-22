# 01 - 领域状态机、枚举字典与并发竞态契约 (Single Source of Truth)

> **版本**: `1.0.0-SNAPSHOT`  
> **规范状态**: FROZEN（第二阶段 5 个微服务与验收测试必须严格遵守）  
> **权威代码实现**: `com.ticket.common.core.enums.*`

---

## 1. 全局状态变更铁律

1. **严禁先 `SELECT` 后无条件 `UPDATE`**：任何订单、支付单、退款单状态推进必须通过对应的枚举 `canTransitionTo(target)` / `assertCanTransitionTo(target)` 守卫校验，且数据库执行层必须携带前置状态 CAS 条件与乐观锁版本递增：
   ```sql
   UPDATE t_order
      SET status = #{targetStatus}, version = version + 1, updated_at = NOW()
    WHERE order_no = #{orderNo}
      AND status = #{expectedStatus};
   ```
2. **受影响行数即竞争裁决**：仅当 `affectedRows == 1` 时视为本次状态跃迁成功；当 `affectedRows == 0` 时，必须重新查询最新状态以区分**幂等重复事件**与**并发竞态冲突**。
3. **金额精度铁律**：全链路所有金额字段均采用 `long`（MySQL `BIGINT NOT NULL`），单位为**人民币分**，命名统一后缀 `_fen` / `Fen`。严禁在任何实体、DTO、账务流水中使用 `float`/`double`。

---

## 2. 订单主状态机 (`OrderStatus` / `t_order.status`)

对应枚举类：`com.ticket.common.core.enums.OrderStatus`

### 2.1 状态枚举定义

| Code | 枚举名 | 语义描述 | 是否终态 |
| :---: | :--- | :--- | :---: |
| `10` | `UNPAID` | 待支付（异步建单落库初始态，15 分钟有效） | 否 |
| `20` | `PAID` | 已支付待出票 | 否 |
| `30` | `ISSUED` | 已出票（电子核销票码已生成，库存已转 `sold`） | **是** |
| `40` | `CANCELLED` | 用户主动取消（库存已触发回补） | 否（允许延迟支付冲突流转至 `60` 或单边账退款完成直接闭环至 `70`） |
| `50` | `CLOSED` | 超时关单（15 分钟延时消息触发，库存已触发回补） | 否（允许延迟支付冲突流转至 `60` 或单边账退款完成直接闭环至 `70`） |
| `60` | `REFUND_PENDING` | 待退款（用户退票或关单后延迟支付冲突冲正） | 否 |
| `70` | `REFUNDED` | 已退款（原路退款完成） | **是** |

### 2.2 合法 CAS 状态流转表 (`OrderStatus.canTransitionTo`)

| 当前状态 (`from`) | 允许流转的目标状态 (`to`) | 触发事件与约束 |
| :--- | :--- | :--- |
| `UNPAID (10)` | `PAID (20)` | 收到 `TOPIC_PAYMENT_SUCCESS`，记录 `paid_time` |
| `UNPAID (10)` | `CANCELLED (40)` | 用户调用 `POST /api/v1/orders/{orderNo}/cancel`，记录 `closed_time`，写 `TOPIC_ORDER_CLOSED` Outbox |
| `UNPAID (10)` | `CLOSED (50)` | 消费 `TOPIC_ORDER_DELAY_CLOSE` 或定时扫表兜底，记录 `closed_time`，写 `TOPIC_ORDER_CLOSED` Outbox |
| `PAID (20)` | `ISSUED (30)` | 实名电子票码生成完毕，写 `TOPIC_ORDER_ISSUED` Outbox |
| `PAID (20)` | `REFUND_PENDING (60)` | 用户申请退票，写 `TOPIC_AUTO_REFUND` Outbox (`USER_APPLY`) |
| `CANCELLED (40)` | `REFUND_PENDING (60)` | **仅限收到延迟支付成功事件**！同时置 `conflict_flag = 1`，写 `TOPIC_AUTO_REFUND` Outbox (`LATE_PAY_CONFLICT`) |
| `CANCELLED (40)` | `REFUNDED (70)` | **单边账直接冲正/对账补退闭环**：支付单已 `PAY_CLOSED` 后遇延迟扣款回调或 `RECONCILE_FIX` 直接完成原路退款并投递 `TOPIC_REFUND_SUCCESS`，CAS 推进至 `REFUNDED(70)` 并置 `conflict_flag = 1` |
| `CLOSED (50)` | `REFUND_PENDING (60)` | **仅限收到延迟支付成功事件**！同时置 `conflict_flag = 1`，写 `TOPIC_AUTO_REFUND` Outbox (`LATE_PAY_CONFLICT`) |
| `CLOSED (50)` | `REFUNDED (70)` | **单边账直接冲正/对账补退闭环**：支付单已 `PAY_CLOSED` 后遇延迟扣款回调或 `RECONCILE_FIX` 直接完成原路退款并投递 `TOPIC_REFUND_SUCCESS`，CAS 推进至 `REFUNDED(70)` 并置 `conflict_flag = 1` |
| `REFUND_PENDING (60)` | `REFUNDED (70)` | 收到 `TOPIC_REFUND_SUCCESS` 退款成功事件 |
| `ISSUED (30)` | *(无)* | 终态，禁止任何流转 |
| `REFUNDED (70)` | *(无)* | 终态，禁止任何流转 |

> **红线禁令**：`CLOSED (50)` 与 `CANCELLED (40)` **严禁**流转回 `PAID (20)`、`ISSUED (30)` 或 `UNPAID (10)`！因为关单/取消已将分桶库存释放给其他用户，复活订单将直接导致一票两卖与超卖。

### 2.3 订单并发竞态处理矩阵

| 当前数据库状态 | 到达事件 | 状态机 CAS 动作 | 库存动作 | 资金动作 |
| :--- | :--- | :--- | :--- | :--- |
| `UNPAID (10)` | `TOPIC_PAYMENT_SUCCESS` | CAS `10 -> 20`，随后生成票码 CAS `20 -> 30`，写 `TOPIC_ORDER_ISSUED` Outbox | `frozen -> sold` (`CONFIRM`) | 正常入账 |
| `UNPAID (10)` | `TOPIC_ORDER_DELAY_CLOSE` | CAS `10 -> 50`，写 `TOPIC_ORDER_CLOSED` Outbox | 回补 DB 分桶 + Redis 分桶 + 释放用户限购 | 通知支付服务关闭支付单 |
| `PAID (20)` / `ISSUED (30)` | `TOPIC_ORDER_DELAY_CLOSE` | CAS `10 -> 50` 返回 `0`，查表确认已付，幂等 ACK | 无动作 | 无动作 |
| `CLOSED (50)` / `CANCELLED (40)` | **延迟到达的 `TOPIC_PAYMENT_SUCCESS`** | 禁止复活！CAS `(50\|40) -> 60` 且 `conflict_flag = 1`，写 `TOPIC_AUTO_REFUND` Outbox | **严禁触碰库存** | 自动原路退款完成后发 `TOPIC_REFUND_SUCCESS` 推进至 `REFUNDED (70)` |
| `CLOSED (50)` / `CANCELLED (40)` / `REFUND_PENDING (60)` | **`TOPIC_REFUND_SUCCESS`**（单边账直冲/对账补退/正常冲正完成） | CAS `(60\|50\|40) -> 70`（若原态为 `50/40` 同步置 `conflict_flag = 1`） | **严禁触碰库存** | 已完成原路退款与冲正记账 |
| `PAID (20)` / `ISSUED (30)` / `REFUND_PENDING (60)` / `REFUNDED (70)` | 重复的 `TOPIC_PAYMENT_SUCCESS` | 幂等识别已处理，直接 ACK | 无动作 | 无动作 |

---

## 3. 支付单状态机 (`PaymentStatus` / `t_payment_order.status`)

对应枚举类：`com.ticket.common.core.enums.PaymentStatus`

### 3.1 状态枚举定义

| Code | 枚举名 | 语义描述 | 是否终态 |
| :---: | :--- | :--- | :---: |
| `10` | `PAY_INIT` | 待支付（收银台创单初始态） | 否 |
| `20` | `PAY_SUCCESS` | 支付成功（已记复式账务分录并写 `TOPIC_PAYMENT_SUCCESS` Outbox） | 否 |
| `30` | `PAY_CLOSED` | 支付关闭（收到 `TOPIC_ORDER_CLOSED` 关闭未付单） | 否（允许延迟扣款回调转 `40`） |
| `40` | `PAY_REFUNDING` | 退款处理中（正常退票或单边账冲正） | 否 |
| `50` | `PAY_REFUNDED` | 已全额退款 | **是** |

### 3.2 合法 CAS 状态流转表 (`PaymentStatus.canTransitionTo`)

| 当前状态 (`from`) | 允许流转的目标状态 (`to`) | 触发事件与动作 |
| :--- | :--- | :--- |
| `PAY_INIT (10)` | `PAY_SUCCESS (20)` | 渠道回调验签+金额校验通过；本地事务写复式分录（借 `CHANNEL_RECEIVABLE` / 贷 `PLATFORM_ESCROW`）+ 写 `TOPIC_PAYMENT_SUCCESS` Outbox |
| `PAY_INIT (10)` | `PAY_CLOSED (30)` | 消费 `TOPIC_ORDER_CLOSED` 关闭未支付单 |
| `PAY_CLOSED (30)` | `PAY_REFUNDING (40)` | **单边账冲正**：渠道在支付单关闭后仍扣款成功并回调；本地事务直接创建 `t_refund_order(LATE_PAY_CONFLICT)`、记入账分录并触发原路退款，严禁流转至 `PAY_SUCCESS (20)` |
| `PAY_SUCCESS (20)` | `PAY_REFUNDING (40)` | 消费 `TOPIC_AUTO_REFUND` 或对账引擎发起冲正退款 |
| `PAY_REFUNDING (40)` | `PAY_REFUNDED (50)` | 渠道退款成功，本地事务记冲正复式分录（借 `PLATFORM_ESCROW` / 贷 `CHANNEL_RECEIVABLE`）并写 `TOPIC_REFUND_SUCCESS` Outbox 通知订单闭环与用户通知 |
| `PAY_REFUNDED (50)` | *(无)* | 终态 |

---

## 4. 退款单状态机 (`RefundStatus` / `t_refund_order.status`)

对应枚举类：`com.ticket.common.core.enums.RefundStatus`、`com.ticket.common.core.enums.RefundReason`

| Code | 枚举名 | 语义描述 | 合法目标状态 |
| :---: | :--- | :--- | :--- |
| `10` | `INIT` | 退款单已创建待发起 | `PROCESSING (20)` |
| `20` | `PROCESSING` | 已调用渠道退款处理中 | `SUCCESS (30)`, `FAILED (40)` |
| `30` | `SUCCESS` | 退款成功（终态） | *(无)* |
| `40` | `FAILED` | 退款失败（允许定时重试） | `PROCESSING (20)` |

退款原因枚举 `RefundReason`：`USER_APPLY`（用户主动退票）、`LATE_PAY_CONFLICT`（关单后延迟支付冲突自动冲正）、`RECONCILE_FIX`（对账引擎自动补退）。

> 唯一性约束：`t_refund_order` 存在 `UNIQUE KEY uk_order_no (order_no)`，保证单笔订单全额退场景下**绝不会重复退款**。

---

## 5. 库存操作流水类型 (`StockOpType` / `t_stock_log.op_type`)

对应枚举类：`com.ticket.common.core.enums.StockOpType`

| Code | 枚举名 | 语义描述 | DB 分桶 SQL 变更公式 |
| :---: | :--- | :--- | :--- |
| `1` | `FREEZE` | 下单预扣锁定 | `available_stock = available_stock - #{count}, frozen_stock = frozen_stock + #{count}`（条件 `available_stock >= #{count}`） |
| `2` | `ROLLBACK` | 关单/取消回补 | `available_stock = available_stock + #{count}, frozen_stock = frozen_stock - #{count}`（条件 `frozen_stock >= #{count}`） |
| `3` | `CONFIRM` | 支付出票核销 | `frozen_stock = frozen_stock - #{count}, sold_stock = sold_stock + #{count}`（条件 `frozen_stock >= #{count}`） |

### 5.1 库存不变量与幂等契约
1. **幂等键**：`t_stock_log` 存在 `UNIQUE KEY uk_order_op (order_no, op_type)`。执行分桶变更前必须在**同一本地事务**内先 `INSERT t_stock_log`，若命中 `DuplicateKeyException` 则视为已执行，直接幂等返回成功。
2. **非负约束**：`t_ticket_stock_bucket` 具备数据库级 `CHECK (available_stock >= 0 AND frozen_stock >= 0 AND sold_stock >= 0)`。
3. **守恒公式**：在未触发尾票归并前，任一分桶满足 `available_stock + frozen_stock + sold_stock == init_stock`；全票档维度始终满足 `SUM(available_stock + frozen_stock + sold_stock) == t_ticket_tier.total_stock`。

---

## 6. Outbox 状态、对账差异类型与辅助枚举

### 6.1 本地消息表状态 (`OutboxStatus` / `t_outbox_message.status`)

对应枚举类：`com.ticket.common.core.enums.OutboxStatus`

| Code | 枚举名 | 语义描述 | 合法流转 |
| :---: | :--- | :--- | :--- |
| `0` | `PENDING` | 待发送 / 重试中 | `SENT (1)`, `DEAD (2)` |
| `1` | `SENT` | 已投递至 RocketMQ | *(终态)* |
| `2` | `DEAD` | 超过最大重试次数（默认 10 次）进入人工告警死信 | `PENDING (0)`（人工重置重放） |

指数退避公式：`next_retry_time = NOW() + min(300s, 5s * 2^retry_count)`。

### 6.2 资金对账差异类型 (`ReconcileDiffType` / `t_reconcile_diff.diff_type`)

对应枚举类：`com.ticket.common.core.enums.ReconcileDiffType`

| 枚举值 | 语义描述 | 可自动修复 (`autoFixable`) | 默认处理策略 |
| :--- | :--- | :---: | :--- |
| `CHANNEL_MORE` | 长款掉单（渠道账单已扣款，本地支付单仍 `PAY_INIT` 或缺失） | 是 | 若订单仍 `UNPAID` 补推 `PAY_SUCCESS` 并发送事件；若已 `CLOSED/CANCELLED` 直接创建冲正退款单 |
| `CONFLICT_UNREFUNDED` | 关单冲突未闭环（渠道已收款，订单已 `CLOSED/CANCELLED` 且无有效退款单） | 是 | 自动创建 `t_refund_order(RECONCILE_FIX)` 发起原路退款 |
| `LOCAL_MORE` | 短款（本地 `PAY_SUCCESS` 但渠道账单无对应收款记录） | 否 | 置 `handle_status = 2 (MANUAL_INTERVENE)` 高优告警人工核查 |
| `AMOUNT_DIFF` | 金额不符（渠道金额与本地支付单金额不等） | 否 | 置 `handle_status = 2 (MANUAL_INTERVENE)` 高优告警人工核查 |

### 6.3 辅助状态枚举
- **`OrderItemStatus` (`t_order_item.item_status`)**：`10:PENDING_ISSUE`（待出票）、`20:ISSUED`（已出票）、`30:VOIDED`（已作废/退票）。
- **`EventStatus` (`t_event.status`)**：`0:DRAFT`（草稿）、`1:WARMED_UP`（待开票/已预热）、`2:ON_SALE`（售票中）、`3:ENDED`（已结束）。

---

## 7. 复式记账会计分录契约 (`t_ledger_entry`)

1. **不可变原则**：`t_ledger_entry` 只允许 `INSERT`，严禁 `UPDATE` / `DELETE`；冲正只能通过生成反向分录实现。
2. **借贷必相等原则**：同一 `voucher_no` 下，所有 `DEBIT` 行 `amount_fen` 之和必须严格等于所有 `CREDIT` 行 `amount_fen` 之和，且 `amount_fen > 0`。
3. **标准分录模板**：
   - **用户支付成功 (`biz_type = PAY`, `biz_no = pay_no`)**：
     - 借 (`DEBIT`): `CHANNEL_RECEIVABLE`（渠道应收），金额 `amount_fen`
     - 贷 (`CREDIT`): `PLATFORM_ESCROW`（平台担保托管），金额 `amount_fen`
   - **原路退款成功 (`biz_type = REFUND`, `biz_no = refund_no`)**：
     - 借 (`DEBIT`): `PLATFORM_ESCROW`（平台担保托管），金额 `refund_amount_fen`
     - 贷 (`CREDIT`): `CHANNEL_RECEIVABLE`（渠道应收），金额 `refund_amount_fen`
4. **防重唯一约束**：`UNIQUE KEY uk_biz_acct_dir (biz_no, account_code, direction)`。
