# 02 - 外部 REST API、Header 透传与内部 OpenFeign 接口契约 (Single Source of Truth)

> **版本**: `1.0.0-SNAPSHOT`  
> **规范状态**: FROZEN（第二阶段 5 个微服务、Gateway 路由与 k6 压测脚本必须严格遵守）  
> **权威代码实现**: `com.ticket.common.core.result.Result`、`com.ticket.common.core.exception.ErrorCode`、`com.ticket.common.api.*`

---

## 1. 统一响应体与错误码契约

### 1.1 统一响应体 `Result<T>`

```json
{
  "code": 0,
  "message": "OK",
  "data": {},
  "traceId": "9f8e7d6c5b4a32109f8e7d6c5b4a3210",
  "timestamp": 1734567890123
}
```

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :---: | :--- |
| `code` | `int` | 是 | `0` 表示业务成功；非 `0` 为 `ErrorCode` 定义的精确错误码 |
| `message` | `string` | 是 | 人类可读提示信息 |
| `data` | `T` | 否 | 业务载荷，无数据时可为 `null` |
| `traceId` | `string` | 是 | 全链路 `X-Trace-Id`（从 SLF4J MDC `traceId` 自动填充） |
| `timestamp` | `long` | 是 | 服务端 UTC 毫秒时间戳 |

### 1.2 全局错误码字典 (`com.ticket.common.core.exception.ErrorCode`)

| 错误码 | 枚举名 | HTTP 状态码 | 含义 |
| :---: | :--- | :---: | :--- |
| `0` | `SUCCESS` | `200` | 成功 |
| `40000` | `BAD_REQUEST` | `400` | 请求参数非法或缺失 |
| `40100` | `UNAUTHORIZED` | `401` | 未登录或 JWT 无效/过期 |
| `40300` | `FORBIDDEN` | `403` | 无权限或账户被风控封禁 |
| `40400` | `NOT_FOUND` | `404` | 资源不存在 |
| `40900` | `CONFLICT` | `409` | 状态冲突或并发修改失败 |
| `42900` | `TOO_MANY_REQUESTS` | `429` | 触发网关/Sentinel 限流或排队人数过多 |
| `50000` | `INTERNAL_ERROR` | `500` | 系统内部异常 |
| `50300` | `SERVICE_UNAVAILABLE` | `503` | 下游依赖超时或熔断降级 |
| `10001` | `USER_NOT_FOUND` | `404` | 用户不存在 |
| `10002` | `INVALID_CREDENTIALS` | `401` | 手机号或密码错误 |
| `10003` | `USER_ALREADY_EXISTS` | `409` | 手机号已注册 |
| `10004` | `HOLDER_DUPLICATE` | `409` | 该观演人身份证已绑定 |
| `10005` | `HOLDER_INVALID` | `400` | 观演人不存在或不属于当前用户 |
| `10006` | `GRAB_TOKEN_INVALID` | `400` | 抢票防刷令牌无效、已消费或已过期 |
| `20001` | `EVENT_NOT_FOUND` | `404` | 演出场次不存在 |
| `20002` | `EVENT_NOT_ON_SALE` | `400` | 演出未开售或已停售 |
| `20003` | `TIER_NOT_FOUND` | `404` | 票档不存在 |
| `20004` | `STOCK_NOT_WARMED_UP` | `409` | 票档库存尚未完成分桶预热 |
| `20005` | `STOCK_SOLD_OUT` | `200` | 很遗憾，当前票档已售罄 |
| `30001` | `DUPLICATE_GRAB_REQUEST` | `400` | 重复提交的抢票请求 (`X-Idempotency-Key` 已存在) |
| `30002` | `LIMIT_EXCEEDED` | `400` | 超出单用户单场限购张数 |
| `30003` | `ORDER_NOT_FOUND` | `404` | 订单不存在 |
| `30004` | `ORDER_STATUS_ILLEGAL` | `409` | 订单当前状态不允许该操作 |
| `30005` | `HOLDER_COUNT_MISMATCH` | `400` | 实名观演人数量与购票张数不一致 |
| `40001` | `PAYMENT_NOT_FOUND` | `404` | 支付单不存在 |
| `40002` | `PAYMENT_SIGN_INVALID` | `400` | 支付渠道回调签名验证失败 |
| `40003` | `PAYMENT_AMOUNT_MISMATCH` | `400` | 回调金额与支付单金额不一致 |
| `40004` | `PAYMENT_STATUS_ILLEGAL` | `409` | 支付单当前状态不允许该操作 |
| `40005` | `REFUND_FAILED` | `500` | 退款调用失败 |

---

## 2. HTTP Header 透传与安全契约

| Header 名称 | 常量名 (`TraceIdConstants`) | 方向与职责 |
| :--- | :--- | :--- |
| `Authorization` | `HEADER_AUTHORIZATION` | 客户端传递 `Bearer <JWT>`；网关校验 HS256 签名与过期时间 |
| `X-User-Id` | `HEADER_USER_ID` | **防伪造铁律**：`ticket-gateway` 必须先剥离客户端原始传入的 `X-User-Id`，验签通过后由网关写入 JWT 解析出的真实 `userId` 再转发下游 |
| `X-Trace-Id` | `HEADER_TRACE_ID` | 若客户端传入合法 16~64 位字母数字则沿用，否则网关生成 32 位无横线 UUID；全程透传至 MDC、HTTP 响应头、OpenFeign、RocketMQ 与 Outbox |
| `X-Idempotency-Key` | `HEADER_IDEMPOTENCY_KEY` | `POST /api/v1/orders/grab` 必填；作为 `limit:{eventId_userId}` Hash field 防重键 |
| `X-Grab-Token` | `HEADER_GRAB_TOKEN` | `POST /api/v1/orders/grab` 必填；由 `POST /api/v1/orders/grab-token` 签发，有效期 30 秒，一次性消费 |

### 2.1 Gateway 免鉴权白名单路径
- `POST /api/v1/auth/login`
- `POST /api/v1/auth/register`
- `GET /api/v1/events/{eventId}`
- `GET /api/v1/events/{eventId}/stock-snapshot`
- `POST /api/v1/payments/callback`（走渠道 HMAC-SHA256 独立验签）
- `POST /api/v1/mock-channel/pay`（演练触发器，按配置支持免鉴权或测试 token）
- `POST /api/v1/admin/**`（压测与演练管理端点，本地开发环境放行，生产应接入运营 RBAC）
- `/actuator/**`（Prometheus 指标抓取，禁止对外网暴露）

---

## 3. 外部 REST API 详细契约（经由 `ticket-gateway :8080`）

### 3.1 用户与防刷模块 (`ticket-user-notify :8081`)

#### 1) `POST /api/v1/auth/login` — 用户登录签发 JWT
- **Request JSON**:
  ```json
  { "phone": "13800138000", "password": "Password123!" }
  ```
- **Response `200 OK` (`Result<LoginResponse>`)**:
  ```json
  { "code": 0, "message": "OK", "data": { "userId": 10001, "phone": "13800138000", "nickname": "测试用户", "accessToken": "eyJhbGciOiJIUzI1NiJ9...", "expiresInSeconds": 7200 } }
  ```

#### 2) `POST /api/v1/holders` — 新增实名观演人（需登录）
- **Headers**: `Authorization: Bearer <jwt>`（网关注入 `X-User-Id`）
- **Request JSON**:
  ```json
  { "realName": "张三", "idCardNo": "310101199901011234" }
  ```
- **Response `200 OK` (`Result<HolderInfoDTO>`)**:
  ```json
  { "code": 0, "message": "OK", "data": { "holderId": 50001, "userId": 10001, "realName": "张三", "idCardMask": "310***********1234", "idCardHash": "sha256hex..." } }
  ```

#### 3) `POST /api/v1/orders/grab-token` — 签发一次性短效抢票防刷令牌（需登录）
- **Headers**: `Authorization: Bearer <jwt>`
- **Request JSON**:
  ```json
  { "eventId": 1001 }
  ```
- **Response `200 OK`**:
  ```json
  { "code": 0, "message": "OK", "data": { "eventId": 1001, "grabToken": "gt_9f8e7d6c...", "expireSeconds": 30 } }
  ```

---

### 3.2 演出与库存模块 (`ticket-inventory :8082`)

#### 4) `GET /api/v1/events/{eventId}` — 演出静态详情（Caffeine + Redis 二级缓存）
- **Response `200 OK`**:
  ```json
  {
    "code": 0, "message": "OK",
    "data": {
      "eventId": 1001, "title": "2026 巅峰巡回演唱会-上海站", "venue": "上海体育场", "city": "上海",
      "showTime": "2026-10-01T19:30:00", "saleStartTime": "2026-09-01T12:00:00", "saleEndTime": "2026-10-01T18:00:00",
      "perUserLimit": 2, "status": 2,
      "tiers": [
        { "tierId": 2001, "tierName": "看台380", "priceFen": 38000, "totalStock": 1600, "bucketCount": 16 },
        { "tierId": 2002, "tierName": "内场1280", "priceFen": 128000, "totalStock": 320, "bucketCount": 16 }
      ]
    }
  }
  ```

#### 5) `GET /api/v1/events/{eventId}/stock-snapshot` — 动态余票状态快照（1s 短缓存聚合）
- **Response `200 OK`**:
  ```json
  {
    "code": 0, "message": "OK",
    "data": {
      "eventId": 1001,
      "tiers": [
        { "tierId": 2001, "tierName": "看台380", "remainingStock": 1520, "stockStatus": "AVAILABLE" },
        { "tierId": 2002, "tierName": "内场1280", "remainingStock": 12, "stockStatus": "TIGHT" }
      ]
    }
  }
  ```
  `stockStatus` 枚举值：`AVAILABLE`（充足）、`TIGHT`（紧张，余票 <= 5% 且 > 0）、`SOLD_OUT`（售罄，`0`）。

#### 6) `POST /api/v1/admin/events/{eventId}/warmup` — 开票库存分桶预热
- **Response `200 OK`**:
  ```json
  {
    "code": 0, "message": "OK",
    "data": { "eventId": 1001, "warmedTiers": 2, "totalBuckets": 32, "totalWarmedStock": 1920 }
  }
  ```

---

### 3.3 交易订单模块 (`ticket-order :8083`)

#### 7) `POST /api/v1/orders/grab` — 核心高并发抢票接口（需登录）
- **Headers**: `Authorization: Bearer <jwt>`, `X-Idempotency-Key: <uuid>`, `X-Grab-Token: <token>`
- **Request JSON**:
  ```json
  { "eventId": 1001, "tierId": 2001, "ticketCount": 2, "holderIds": [50001, 50002] }
  ```
- **Response**:
  - 预扣成功并提交事务消息 -> **HTTP `202 Accepted`**：
    ```json
    { "code": 0, "message": "抢票请求已受理，正在异步出单", "data": { "orderNo": "ORD189234567890123456", "hitBucket": 7, "status": "QUEUING" } }
    ```
  - 全部探测分桶售罄 -> **HTTP `200 OK`**，`code = 20005` (`STOCK_SOLD_OUT`)
  - 重复请求 (`X-Idempotency-Key` 命中) -> **HTTP `400 Bad Request`**，`code = 30001` (`DUPLICATE_GRAB_REQUEST`)
  - 超出限购 -> **HTTP `400 Bad Request`**，`code = 30002` (`LIMIT_EXCEEDED`)

#### 8) `GET /api/v1/orders/{orderNo}` — 查询订单详情与出票状态（需登录且校验归属 `X-User-Id`）
- **Response `200 OK`**:
  ```json
  {
    "code": 0, "message": "OK",
    "data": {
      "orderNo": "ORD189234567890123456", "userId": 10001, "eventId": 1001, "tierId": 2001, "bucketNo": 7,
      "ticketCount": 2, "unitPriceFen": 38000, "totalAmountFen": 76000,
      "status": 30, "statusDesc": "已出票", "conflictFlag": 0,
      "expireTime": "2026-09-01T12:15:00", "paidTime": "2026-09-01T12:02:11",
      "items": [
        { "holderId": 50001, "holderName": "张三", "ticketCode": "TCK-9A8B7C6D", "itemStatus": 20 }
      ]
    }
  }
  ```

#### 9) `POST /api/v1/orders/{orderNo}/cancel` — 用户主动取消未支付订单（需登录）
- **Response `200 OK`**:
  ```json
  { "code": 0, "message": "OK", "data": { "orderNo": "ORD189234567890123456", "status": 40 } }
  ```

---

### 3.4 支付、故障模拟与对账模块 (`ticket-payment-ledger :8084`)

#### 10) `POST /api/v1/payments/create` — 拉起收银台生成支付单（需登录）
- **Request JSON**:
  ```json
  { "orderNo": "ORD189234567890123456", "channel": "MOCK_PAY" }
  ```
- **Response `200 OK`**:
  ```json
  { "code": 0, "message": "OK", "data": { "payNo": "PAY189234567899999999", "orderNo": "ORD189234567890123456", "amountFen": 76000, "status": 10, "channel": "MOCK_PAY" } }
  ```

#### 11) `POST /api/v1/mock-channel/pay` — 模拟第三方支付渠道触发器（支持混沌故障注入）
- **Request JSON**:
  ```json
  {
    "payNo": "PAY189234567899999999",
    "delaySeconds": 0,
    "repeatCount": 1,
    "dropCallback": false
  }
  ```
  - `delaySeconds`：延迟多少秒后回调（例如 `910` 模拟 15 分钟关单后延迟支付冲突）
  - `repeatCount`：并发重复回调次数（例如 `10` 模拟重复回调风暴）
  - `dropCallback`：若为 `true`，仅落 `t_mock_channel_bill` 渠道账单但阻断回调，用于演练 3 离线对账自愈
- **Response `200 OK`**:
  ```json
  { "code": 0, "message": "OK", "data": { "channelTradeNo": "CH2026090100001", "payNo": "PAY189234567899999999", "scheduledCallbacks": 1, "dropCallback": false } }
  ```

#### 12) `POST /api/v1/payments/callback` — 接收第三方支付渠道异步回调
- **Request JSON**:
  ```json
  {
    "payNo": "PAY189234567899999999",
    "orderNo": "ORD189234567890123456",
    "channelTradeNo": "CH2026090100001",
    "amountFen": 76000,
    "timestamp": 1734567890123,
    "signature": "hmac_sha256_hex_of_canonical_string"
  }
  ```
  - 签名原文规范：`payNo=<payNo>&orderNo=<orderNo>&channelTradeNo=<channelTradeNo>&amountFen=<amountFen>&timestamp=<timestamp>` 使用渠道共享密钥做 `HmacSHA256` 小写十六进制摘要。
- **Response `200 OK`**: 验签成功并处理/幂等完成返回 `Result.ok("SUCCESS")`。

#### 13) `POST /api/v1/admin/reconcile/trigger` — 手动触发指定日期对账批次
- **Request JSON**:
  ```json
  { "billDate": "2026-09-01" }
  ```
- **Response `200 OK`**:
  ```json
  {
    "code": 0, "message": "OK",
    "data": {
      "batchNo": "REC202609010001", "billDate": "2026-09-01",
      "totalChecked": 100, "matchedCount": 98, "diffCount": 2, "autoFixedCount": 2, "manualCount": 0
    }
  }
  ```

---

## 4. 内部 OpenFeign 接口契约 (`ticket-common-api`)

### 4.1 治理、连接池、超时与业务错误码透传约束（V2 升级）
- **倒金字塔超时**：Gateway `3000ms` > Feign `readTimeout = 1200ms`, `connectTimeout = 500ms`。
- **HTTP 连接池标准**：所有 OpenFeign 调用方（`ticket-order`、`ticket-payment-ledger`）必须引入 `io.github.openfeign:feign-hc5`（父 POM 已锁定版本）并启用 Apache HttpClient 5 连接池，禁止高并发下使用默认 `HttpURLConnection`。
- **重试禁令**：写接口（含令牌消费 `verifyAndConsumeGrabToken` 与合并预检 `verifyGrabTokenAndHolders`）**严禁开启重试**；仅幂等读接口最多允许重试 1 次。
- **TraceID 透传**：所有调用方必须配置 Feign `RequestInterceptor`，将 MDC 中的 `X-Trace-Id` 写入出站请求头。
- **下游业务错误码透传规范（修复 `BUG-04`）**：
  - 所有调用方必须注册公共解码器 `com.ticket.common.api.codec.ResultFeignErrorDecoder` 作为 Feign `ErrorDecoder` Bean。
  - 当下游返回非 2xx 响应时，`ResultFeignErrorDecoder` 必须安全解析响应体 JSON 中的 `code`/`message`，通过 `ErrorCode.findByCode(code)` 映射为精确的 `BizException(ErrorCode, message)` 抛出，由调用方全局异常处理器返回对应 HTTP 状态码与业务 `Result`，**严禁将下游 4xx 业务异常包装为 HTTP `500` 对外泄露**。
  - 若下游响应体非标准 `Result` JSON 或为空：HTTP `400 -> BAD_REQUEST`、`401 -> UNAUTHORIZED`、`403 -> FORBIDDEN`、`404 -> NOT_FOUND`、`409 -> CONFLICT`、`429 -> TOO_MANY_REQUESTS`、其余 `4xx -> BAD_REQUEST`、`5xx -> SERVICE_UNAVAILABLE`。

### 4.2 接口全限定名与方法签名清单

#### 1) `com.ticket.common.api.client.UserHolderFeignClient`
- `@FeignClient(name = "ticket-user-notify", path = "/internal/v1/users")`
- 方法清单：
  - **`@PostMapping("/grab/precheck")`（V2 合并抢票预检接口，主路径必用）**
    `Result<List<HolderInfoDTO>> verifyGrabTokenAndHolders(@RequestBody GrabPrecheckRequest request);`
    - **执行顺序铁律**：先通过 `ticket-user-notify` 本地 Caffeine + Redis 缓存校验 `holderIds` 均归属 `userId` 且未删除（校验失败直接返回 `400 / 10005 HOLDER_INVALID`，**不消耗**用户合法 `grabToken`）；全部观演人合法后，再执行 Redis Lua 脚本原子校验并一次性删除 `grab:token:{eventId}:{userId}`（无效/已消费返回 `400 / 10006 GRAB_TOKEN_INVALID`）。将原 2 次串行 Feign + 1 次 DB 查询压缩为 **1 次连接池 RPC + 0 次热路径 DB 查询**。
  - `@PostMapping("/holders/validate")`（保留向后兼容）
    `Result<List<HolderInfoDTO>> validateAndGetHolders(@RequestBody ValidateHoldersRequest request);`
  - `@PostMapping("/grab-token/verify")`（保留向后兼容）
    `Result<Boolean> verifyAndConsumeGrabToken(@RequestParam("eventId") Long eventId, @RequestParam("userId") Long userId, @RequestParam("grabToken") String grabToken);`

#### 2) `com.ticket.common.api.client.InventoryFeignClient`
- `@FeignClient(name = "ticket-inventory", path = "/internal/v1/inventory")`
- 方法清单：
  - `@GetMapping("/tiers/{tierId}")`
    `Result<EventTierSnapshotDTO> getTierSnapshot(@PathVariable("tierId") Long tierId);`
  - `@GetMapping("/tiers/{tierId}/remaining")`
    `Result<Integer> getTierTotalRemainingStock(@PathVariable("tierId") Long tierId);`

#### 3) `com.ticket.common.api.client.OrderQueryFeignClient`
- `@FeignClient(name = "ticket-order", path = "/internal/v1/orders")`
- 方法清单：
  - `@GetMapping("/{orderNo}")`
    `Result<OrderSnapshotDTO> getOrderSnapshot(@PathVariable("orderNo") String orderNo);`

### 4.3 公共 DTO 与解码器清单 (`com.ticket.common.api.*`)
- `dto.GrabPrecheckRequest`: `Long eventId`, `Long userId`, `String grabToken`, `List<Long> holderIds`
- `dto.ValidateHoldersRequest`: `Long userId`, `List<Long> holderIds`
- `dto.HolderInfoDTO`: `Long holderId`, `Long userId`, `String realName`, `String idCardMask`, `String idCardHash`
- `dto.EventTierSnapshotDTO`: `Long eventId`, `Long tierId`, `String eventTitle`, `String tierName`, `Long priceFen`, `Integer perUserLimit`, `Integer bucketCount`, `Integer eventStatus`, `LocalDateTime saleStartTime`, `LocalDateTime saleEndTime`
- `dto.OrderSnapshotDTO`: `String orderNo`, `Long userId`, `Long eventId`, `Long tierId`, `Integer bucketNo`, `Integer ticketCount`, `Long unitPriceFen`, `Long totalAmountFen`, `Integer status`, `Integer conflictFlag`, `LocalDateTime expireTime`
- `codec.ResultFeignErrorDecoder`: 通用 OpenFeign `ErrorDecoder` 实现，透传下游 `Result` 错误码为 `BizException`
