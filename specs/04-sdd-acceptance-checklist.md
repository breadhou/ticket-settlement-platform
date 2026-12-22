# 04 - SDD 分模块可量化验收检查清单 (Acceptance Checklist)

> **版本**: `1.0.0-SNAPSHOT`  
> **用途**: 作为第二阶段各微服务并行开发自检与主代理最终验收的唯一核验清单。每项必须可运行、可复现、可度量。

---

## 模块 0：父工程与公共底座 (`pom.xml` + `ticket-common`)

- [ ] **AC-0.1 编译与本地安装**：在根目录执行 `mvn clean install`，`ticket-settlement-platform` 与 `ticket-common`（4 个子模块）100% 编译通过且安装至本地 `.m2` 仓库。
- [ ] **AC-0.2 版本锁定合规**：父 POM 统一锁定 Spring Boot `3.2.5`、Spring Cloud `2023.0.1`、Spring Cloud Alibaba `2023.0.1.0`、MyBatis-Plus `3.5.7`、RocketMQ Spring Boot `2.3.0`、JJWT `0.12.5`、JDK `17`、UTF-8。
- [ ] **AC-0.3 状态机守卫单测通过**：覆盖 `OrderStatus`、`PaymentStatus`、`RefundStatus`、`OutboxStatus` 全部合法与非法流转，显式验证 `CLOSED(50) -> PAID(20)/ISSUED(30)` 与 `CANCELLED(40) -> PAID(20)/ISSUED(30)` 被拦截，而 `CLOSED(50)/CANCELLED(40) -> REFUND_PENDING(60)` 与单边账直冲闭环 `CLOSED(50)/CANCELLED(40) -> REFUNDED(70)` 放行。
- [ ] **AC-0.4 Snowflake 并发唯一性单测通过**：多线程高并发生成 50,000+ ID 无重复、严格单调递增，且时钟回拨保护逻辑生效。
- [ ] **AC-0.5 金额与 JWT 单测通过**：`MoneyUtils` 基于 `long` 分无精度丢失与溢出保护；`JwtUtils` HS256 签发/解析/篡改拦截/过期拦截均通过。
- [ ] **AC-0.6 Redis Hash Tag 与 4 Lua 脚本单测通过**：验证 `stockKey` 与 `reservationKey` 共享完全相同的 `{tierId_bucketNo}` Hash Tag；验证 4 个 `.lua` 文件均可从 classpath 正常加载并通过 `TicketRedisLuaExecutor` 参数映射。
- [ ] **AC-0.7 零耦合契约检查**：`ticket-common-api` 不包含任何 Spring Web MVC Server / JDBC / MyBatis 依赖。

---

## 模块 1：`ticket-gateway` (`:8080`)

- [ ] **AC-1.1 路由转发正确**：将 `/api/v1/auth/**`, `/api/v1/holders/**`, `/api/v1/orders/grab-token` 路由至 `ticket-user-notify`；`/api/v1/events/**`, `/api/v1/admin/events/**` 路由至 `ticket-inventory`；`/api/v1/orders/**` 路由至 `ticket-order`；`/api/v1/payments/**`, `/api/v1/mock-channel/**`, `/api/v1/admin/reconcile/**` 路由至 `ticket-payment-ledger`。
- [ ] **AC-1.2 JWT 验签与防伪造 `X-User-Id`**：未带或伪造 JWT 访问受保护接口返回 `401` (`code=40100`)；客户端伪造传入 `X-User-Id` 会被网关覆盖为 JWT 内真实 `userId`。
- [ ] **AC-1.3 全链路 `X-Trace-Id` 注入**：每次请求均在下游请求头、网关响应头和日志 MDC 中体现一致的 `X-Trace-Id`。
- [ ] **AC-1.4 限流保护与超时倒金字塔**：配置路由超时 `3000ms`；接入 Sentinel/限流规则，触发限流时返回标准 `Result` (`code=42900`, HTTP `429`)。

---

## 模块 2：`ticket-user-notify` (`:8081` / `db_ticket_user`)

- [ ] **AC-2.1 登录与鉴权**：`POST /api/v1/auth/login` 使用 BCrypt 校验密码并通过 `JwtUtils` 签发 HS256 JWT。
- [ ] **AC-2.2 实名观演人脱敏与去重**：`POST /api/v1/holders` 存储脱敏身份证号（如 `310***********1234`）与加盐 SHA-256 哈希；同一用户重复添加同一身份证返回 `code=10004`。
- [ ] **AC-2.3 抢票防刷令牌**：`POST /api/v1/orders/grab-token` 生成 30s TTL 令牌写入 `grab:token:{eventId}:{userId}`；内部 Feign 接口 `verifyAndConsumeGrabToken` 原子消费（Lua/GETDEL），二次复用返回 `false`。
- [ ] **AC-2.4 通知幂等消费**：消费 `TOPIC_ORDER_ISSUED` 与 `TOPIC_REFUND_SUCCESS` 均写入 `t_mq_consume_log` 防重，重复投递仅执行一次出票/退款通知。

---

## 模块 3：`ticket-inventory` (`:8082` / `db_ticket_inventory`)

- [ ] **AC-3.1 多级缓存读路径**：`GET /api/v1/events/{eventId}` 遵循 Caffeine(30s) -> Redis(10min±120s) -> Redisson 互斥锁双重检查 -> MySQL；不存在的 `eventId` 写入 `"NULL"` 空值缓存(60s)防穿透。
- [ ] **AC-3.2 广播缓存失效**：修改演出信息后发送 `TOPIC_CACHE_INVALIDATE` 广播消息，所有节点清除 Caffeine 本地缓存。
- [ ] **AC-3.3 分桶预热与余票快照**：`POST /api/v1/admin/events/{eventId}/warmup` 将各票档按 `bucket_count` 写入 MySQL `t_ticket_stock_bucket` 并同步初始化 Redis `stock:{tierId_bucketNo}`；`GET /api/v1/events/{eventId}/stock-snapshot` 1s 短缓存聚合展示余票状态。
- [ ] **AC-3.4 幂等 DB 库存扣减/回补/核销**：
  - 消费 `TOPIC_STOCK_DEDUCT_DB`：`t_stock_log(FREEZE)` + `available -> frozen`。
  - 消费 `TOPIC_ORDER_CLOSED`：`t_stock_log(ROLLBACK)` + `frozen -> available` + 执行 `bucket_rollback.lua` + `limit_release.lua`。
  - 消费 `TOPIC_ORDER_ISSUED`：`t_stock_log(CONFIRM)` + `frozen -> sold`。
  - 同一消息重复消费 5 次，分桶库存数字完全不变。
- [ ] **AC-3.5 尾票防少卖归并任务**：定时检测票档总剩余 `<= 5%` 或 `<= 32` 张时，将 `1..15` 号桶余票归并至 `0` 号主桶并置 `stock:mode:{tierId} = MERGED`，记录指标 `ticket_bucket_borrow_total`。

---

## 模块 4：`ticket-order` (`:8083` / `db_ticket_order`)

- [ ] **AC-4.1 抢票编排与防废流量**：`POST /api/v1/orders/grab` 校验 `X-Idempotency-Key`、`X-Grab-Token`、Caffeine 1s 售罄屏障、实名观演人数量匹配、执行 `limit_reserve.lua`、发送 `TOPIC_ORDER_CREATE` 事务消息。
- [ ] **AC-4.2 环形探测跨桶借调 + 事务回查**：`executeLocalTransaction` 最多环形探测 `K=3` 个分桶调用 `bucket_deduct.lua`；命中则 `COMMIT` 返回 HTTP `202`；全部售罄则执行 `limit_release.lua` 并 `ROLLBACK` 返回 `code=20005`；`checkLocalTransaction` 通过 `hasReservation(...)` 精确裁决。
- [ ] **AC-4.3 异步建单 + 15 分钟延时关单**：消费 `TOPIC_ORDER_CREATE` 在同一事务内写入 `t_order(UNPAID)`、`t_order_item`、`t_outbox_message(TOPIC_STOCK_DEDUCT_DB)`，并发送 15 分钟延时消息 `TOPIC_ORDER_DELAY_CLOSE`。
- [ ] **AC-4.4 超时关单与主动取消**：CAS `UNPAID(10) -> CLOSED(50) / CANCELLED(40)` + 写 `TOPIC_ORDER_CLOSED` Outbox；定时兜底扫表 `idx_status_expire` 防止延时消息丢失。
- [ ] **AC-4.5 支付成功推进、冲突冲正与退款闭环**：
  - 消费 `TOPIC_PAYMENT_SUCCESS`：`UNPAID(10)` -> CAS `PAID(20)` -> 生成票码 `ISSUED(30)` -> 写 `TOPIC_ORDER_ISSUED` Outbox；若订单已 `CLOSED(50)` 或 `CANCELLED(40)` -> **严禁转 `PAID/ISSUED`**！必须 CAS 转 `REFUND_PENDING(60)`、置 `conflict_flag = 1`、写 `TOPIC_AUTO_REFUND` Outbox，指标 `ticket_payment_conflict_refund_total` +1。
  - 消费 `TOPIC_REFUND_SUCCESS`：支持将 `REFUND_PENDING(60)` 以及单边账直冲/对账补退场景下的 `CLOSED(50)` / `CANCELLED(40)` 通过 CAS 推进至终态 `REFUNDED(70)`（若原态为 `50/40` 同步置 `conflict_flag = 1`），严禁触碰库存。
- [ ] **AC-4.6 线程隔离与 MDC**：配置独立 `grabExecutor`（拒绝策略快速失败，严禁 `CallerRunsPolicy`）与 `outboxSendExecutor`，全部装配 `MdcTaskDecorator`。

---

## 模块 5：`ticket-payment-ledger` (`:8084` / `db_ticket_payment`)

- [ ] **AC-5.1 收银台创单**：`POST /api/v1/payments/create` 通过 `OrderQueryFeignClient` 核验订单状态为 `UNPAID` 及金额，幂等创建 `t_payment_order(PAY_INIT)`。
- [ ] **AC-5.2 模拟渠道故障注入**：`POST /api/v1/mock-channel/pay` 支持 `delaySeconds`、`repeatCount`、`dropCallback` 三个演练参数，并落真实渠道账单 `t_mock_channel_bill`。
- [ ] **AC-5.3 回调验签 + 金额核验 + 复式记账**：`POST /api/v1/payments/callback` 校验 HMAC-SHA256 签名与 `amountFen`，CAS `PAY_INIT -> PAY_SUCCESS` 同时在**同一事务**插入借贷平衡的 2 条 `t_ledger_entry` 与 `t_outbox_message(TOPIC_PAYMENT_SUCCESS)`；若支付单已是 `PAY_CLOSED(30)` 则 CAS 转 `PAY_REFUNDING(40)` 自动创建退款单冲正。
- [ ] **AC-5.4 自动冲正退款闭环**：消费 `TOPIC_AUTO_REFUND`（以及 `PAY_CLOSED` 单边账直冲与对账 `RECONCILE_FIX`）幂等创建 `t_refund_order`（唯一索引 `uk_order_no` 防重），发起渠道退款并在同一本地事务写入反向复式分录、推进支付单至 `PAY_REFUNDED(50)`、写 `TOPIC_REFUND_SUCCESS` Outbox 通知订单闭环至 `REFUNDED(70)` 与用户退款通知。
- [ ] **AC-5.5 离线/准实时对账自愈**：`POST /api/v1/admin/reconcile/trigger` 与定时任务比对 `t_mock_channel_bill` 与本地支付/订单，自动识别并修复 `CHANNEL_MORE` 与 `CONFLICT_UNREFUNDED`，将 `LOCAL_MORE` / `AMOUNT_DIFF` 标记 `MANUAL_INTERVENE`，记录 `ticket_reconcile_diff_total`。

---

## 端到端混沌演练与可观测性终验标准

- [ ] **AC-E2E.1 演练 1（10 次并发重复回调风暴）**：`repeatCount=10` 轰击后，`t_payment_order` 状态正确、`t_ledger_entry` 仅 2 条分录（借贷相等）、`t_order` 仅流转 1 次。
- [ ] **AC-E2E.2 演练 2（超时关单 + 延迟支付并发冲正）**：关单且余票售罄后延迟回调到达，结果满足 **0 超卖、订单为 `REFUNDED(70)` 且 `conflict_flag=1`、复式账本净额为 0**。
- [ ] **AC-E2E.3 演练 3（渠道掉单离线对账自愈）**：`dropCallback=true` 制造渠道长款后触发对账，系统识别 `CHANNEL_MORE` 并自动补单或冲正，修复率 **100%**。
- [ ] **AC-E2E.4 Prometheus 业务指标就绪**：5 个服务均暴露 `/actuator/prometheus`，且 5 项核心业务指标（`ticket_grab_requests_total`, `ticket_bucket_borrow_total`, `ticket_payment_conflict_refund_total`, `ticket_outbox_pending_gauge`, `ticket_reconcile_diff_total`）均可正常采集。

---

## V2 性能优化与实测缺陷闭环验收清单 (`AC-PERF.1 ~ AC-PERF.5` & `BUG-01 ~ BUG-07`)

### V2 性能优化验收 (`AC-PERF`)
- [ ] **AC-PERF.1 合并抢票预检与观演人二级缓存**：`ticket-user-notify` 实现 `POST /internal/v1/users/grab/precheck`（先走 Caffeine+Redis 缓存校验观演人，校验通过再 Lua 原子核销 `grabToken`），`ticket-order` 抢票主链路改为单次调用 `UserHolderFeignClient.verifyGrabTokenAndHolders`，热路径 0 次用户库 SQL 查询。
- [ ] **AC-PERF.2 OpenFeign Apache HttpClient 5 连接池**：根 `pom.xml` 管理 `io.github.openfeign:feign-hc5`，`ticket-order` 与 `ticket-payment-ledger` 启用 HC5 连接池并配置最大连接/每路由连接上限，消除短连接抖动与 `HttpURLConnection` 瓶颈。
- [ ] **AC-PERF.3 线程池与 Tomcat 队列正序对齐**：各业务服务调优 `server.tomcat.accept-count >= 500` 防 `Connection refused`；`ticket-order` 调优 `grabExecutor` 并发度与队列容量（确保过载时由 `grabExecutor` 快速失败返回 `429 / 42900` 且准确计数 `rejected` 指标，不出现队列与 Tomcat 倒挂）。
- [ ] **AC-PERF.4 LoadBalancer 缓存与 Broker 并发调优**：网关与核心服务接入 Caffeine 缓存 Spring Cloud LoadBalancer 实例列表；RocketMQ Broker 提升 `sendMessageThreadPoolNums=32` 并开启 `useReentrantLockWhenPutMessage=true`，通过 `init-topics.sh` 预创建全部 9 个 Topic 消除首单 17s 冷启动延迟。
- [ ] **AC-PERF.5 压测吞吐与守恒复核**：2,000 压测用户池下复跑高并发抢票压测，相比 V1 基线（`324 req/s, P99 237ms`）吞吐与 P99 延迟取得显著跃升，同时保持 **0 超卖、0 少卖、0 重复单、0 非预期 HTTP 500、三库 Outbox 积压 0**。

### 实测缺陷闭环验收 (`BUG-01 ~ BUG-07`)
- [ ] **BUG-01 (P0 - Gateway Bean 冲突)**：`GatewayProperties` 使用非冲突 Bean 名（`@Component("ticketGatewayProperties")`），并具备 `@SpringBootTest` 启动上下文冒烟单测保障。
- [ ] **BUG-02 (P1 - 种子密码哈希不匹配)**：`deploy/sql/init.sql` 测试用户 `10001~10005` 的 `password_hash` 经真实 `BCryptPasswordEncoder.matches("secret", hash) == true` 验证通过，并在 `ticket-user-notify` 单测固化校验。
- [ ] **BUG-03 (P2 - RocketMQ 首次建 Topic 冷启动)**：提供纯 LF `deploy/rocketmq/init-topics.sh` 一键预创建全部 9 个 Topic，消除首条消息 17s 延迟。
- [ ] **BUG-04 (P2 - Feign 4xx 业务错误码透传)**：`ticket-common-api` 提供 `ResultFeignErrorDecoder` 并在调用方装配；下游返回 `400 / 10005`（观演人不归属）或 `400 / 10006`（令牌无效）时，上游精确透传业务 `ErrorCode` 与对应 4xx 状态码，绝不返回 `HTTP 500`。
- [ ] **BUG-05 (P3 - `grabExecutor` 拒绝指标漏记)**：`grabExecutor` 满载拒绝时准确递增 `ticket_grab_requests_total{result="rejected"}` 并返回 `429 / 42900`。
- [ ] **BUG-06 (P2 - Redis Cluster 跨槽 `multiGet`)**：`ticket-inventory` 及全仓消除跨不同 `{tierId_bucketNo}` Hash Tag 的 `multiGet`，统一改用 `TicketRedisLuaExecutor.getBucketStocks` / `sumBucketStocks` 逐桶读取。
- [ ] **BUG-07 (P2 - 尾票归并与在途 `FREEZE` 竞态)**：`MERGED` 模式下原桶 DB 扣减返回 0 时回退扣 `0` 号桶并记录真实桶号于 `t_stock_log(FREEZE)`；`ROLLBACK`/`CONFIRM` 按 `t_stock_log(FREEZE).bucket_no` 精准执行；尾票归并任务持续清扫归并后退回非 0 桶的残余库存。
