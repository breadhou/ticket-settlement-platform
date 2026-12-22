# 高并发票务交易与清结算微服务平台 (`ticket-settlement-platform`)

面向互联网生产级场景构建的高并发票务交易与清结算微服务平台（Spring Boot 3 + JDK 17 + Spring Cloud Alibaba + RocketMQ 5.2 + Redis 7.2 + MySQL 8.0）。

> **核心设计定位**：围绕**热点库存 16 分桶治理、跨服务最终一致性、支付与关单并发竞态自动冲正、复式账务与离线对账自愈、全链路可观测与三阶段渐进式压测调优**构建完整的工程闭环。

---

## 1. 架构亮点

| 维度 | 核心设计 | 实盘验证结论（单机 16C / 15.2GB 混部参考） |
| :--- | :--- | :--- |
| **高并发读** | Caffeine + Redis 二级缓存（TTL 随机抖动、防击穿互斥锁、空值防穿透）+ RocketMQ 广播失效 | 直连 Caffeine L1 **`~25,000 req/s`（P99 `18.82ms`）**；经网关 `c=400` **`12,079 req/s`（P99 `76.60ms`，0 个 500）** |
| **高并发写** | 16 分桶逻辑拆分 + Redis Hash Tag 同 Slot Lua 原子预扣 + 环形跨桶借调 + 尾票归并 | 抢票峰值由 `324.00` 提至 **`612.36 req/s`（`+89.0%`）**；异步建单峰值 **`527 orders/s`（`2.58×`）**；**0 超卖 / 0 少卖** |
| **最终一致性** | JVM 售罄屏障 + RocketMQ 事务半消息（凭 `resv` 凭证回查）+ Transactional Outbox + 消费幂等表 | 7/7 历史缺陷闭环、135/135 单测全绿、`t_stock_log` 与三库 Outbox **100% 守恒** |
| **资金与账务安全** | 全链路金额 **`BIGINT`（分）** 存储；状态机 CAS 条件更新；关单后延迟支付自动原路冲正退款；不可变复式记账 + 离线对账补偿引擎 | 3 场混沌演练 **100% 通过**（托管净额恒为 `0`、0 吞钱 / 0 一票两卖） |

---

## 2. 实盘验证与 V1→V2 性能调优对比实录

> **客观测试环境声明**：以下数据均实测于 **Windows 11 16 逻辑核 / 15.2 GB 单机混部环境** —— 同时运行 5 个微服务 JVM（各 `160~192MB` 堆）、宿主机 MySQL 8.0（双一落盘 `innodb_flush_log_at_trx_commit=1`）、WSL2 原生 Docker 4 容器（经 NAT 转发）与 Node.js HTTP Keep-Alive 压测器。单机混部下的物理瓶颈主要来自 WSL2 NAT 跨界 RTT 与单机资源争抢；生产多机部署具备进一步线性扩展空间。

### 2.1 质量与不变量基线

- **缺陷闭环**：压测与冷眼审计暴露的 **7/7 历史缺陷（`BUG-01 ~ BUG-07`）全部在线验证修复**（涵盖网关 Bean 冲突、种子 BCrypt 哈希、RocketMQ 17s 冷启动、Feign 错误码透传、拒绝策略漏记指标、`multiGet` 跨 Slot `CROSSSLOT`、`MERGED` 态残余库存归并）。
- **测试覆盖**：11/11 Maven 模块 `BUILD SUCCESS`，**135/135 单元测试全绿（0 失败 / 0 错误）**。
- **混沌演练**：重复回调风暴（10 并发仅 2 条复式分录）、取消/关单后延迟支付自动冲正退款（托管净额 `0`）、渠道掉单离线对账自愈（`UNPAID` 自动补推 + `CANCELLED` 自动补退）**3 场演练 100% 通过**。
- **数据守恒**：`V2_T5`（2,400 人抢 1,600 张）排空后 `t_order = 1,600`（16 分桶每桶恰好 `100` 单）、`init=1600 / available=0 / frozen=1600 / sold=0`、`t_stock_log(FREEZE) = 1,600`、三库 Outbox `PENDING = 0`（**0 超卖 / 0 少卖 / 0 错误**）。

### 2.2 V1 → V2 核心指标对比

| 链路 / 场景 | V1 实测 | V2 调优后实测 | 提升幅度 |
| :--- | :--- | :--- | :--- |
| **读链路：详情直连 L1**（`c=200`） | `25,013.69 req/s` / P99 `20.15ms` / `0` 500 | `24,903.98 req/s` / P99 **`18.82ms`** / `0` 500 | 稳定 ~25k rps |
| **读链路：详情经网关**（`c=400`） | `10,557.70 req/s` / P99 `148.89ms` / `38` 500 | **`12,078.79 req/s`** / P99 **`76.60ms`** / **`0` 500** | **QPS +14.4%，P99 -48.6%，500 清零** |
| **读链路：防穿透空值缓存**（`c=100`） | `4,934.57 req/s` / P99 `87.89ms` | **`5,585.30 req/s`** / P99 **`53.23ms`** | **QPS +13.2%，P99 -39.4%** |
| **限流与异常透传**（`T4`） | `4` 次 HTTP 500（`10005` 泄漏） | **`0` 次 HTTP 500**（`784/784` 精确返回 `400/10005`） | **500 清零** |
| **令牌预取冷启动**（`2,400`, `c=200`） | `2,361/2,400`（`39` HTTP 500） | **`2,400/2,400`（`0` 错误）** | **冷启动 500 清零** |
| **核心抢票峰值**（`T6b`, `c=64`） | `324.00 req/s` / Avg `195.51ms` / P50 `213.46ms` | **`612.36 req/s`** / Avg **`100.30ms`** / P50 **`92.42ms`** | **QPS +89.0%，Avg -48.7%，P50 -56.7%** |
| **异步出单吞吐峰值**（`T5`） | `204 orders/s`（`214.47 req/s` 洪峰） | **`527 orders/s`**（`305.00 req/s` 洪峰，`+42.2%`） | **2.58×** |

---

## 3. 微服务拓扑与四库物理隔离

| 服务模块 | 端口 | 独立数据库 | 核心职责 |
| :--- | :--- | :--- | :--- |
| `ticket-gateway` | `8080` | 无状态 | 统一路由、JWT 鉴权、Sentinel 入口限流、全局 `X-Trace-Id` 注入 |
| `ticket-user-notify` | `8081` | `db_ticket_user` | 用户登录、实名观演人（身份证 SHA-256 哈希脱敏）、抢票防刷令牌签发、异步通知 |
| `ticket-inventory` | `8082` | `db_ticket_inventory` | 场次/票档管理、二级缓存与广播失效、库存 16 分桶预热、DB 分桶扣减/回补/核销 |
| `ticket-order` | `8083` | `db_ticket_order` | 高并发抢票编排、Lua 预扣 + 事务消息、订单状态机 CAS、15min 延时关单 |
| `ticket-payment-ledger` | `8084` | `db_ticket_payment` | 收银台支付单、可注入故障模拟渠道、自动冲正退款、复式记账、离线对账引擎 |

数据库初始化脚本位于 [deploy/sql/init.sql](deploy/sql/init.sql)，共包含 **4 个独立数据库、21 张业务与可靠性表**：

- **`db_ticket_user`**：`t_user`、`t_ticket_holder`、`t_mq_consume_log`
- **`db_ticket_inventory`**：`t_event`、`t_ticket_tier`、`t_ticket_stock_bucket`（含非负 `CHECK` 约束）、`t_stock_log`、`t_outbox_message`、`t_mq_consume_log`
- **`db_ticket_order`**：`t_order`、`t_order_item`、`t_outbox_message`、`t_mq_consume_log`
- **`db_ticket_payment`**：`t_payment_order`、`t_refund_order`、`t_ledger_entry`、`t_mock_channel_bill`、`t_reconcile_batch`、`t_reconcile_diff`、`t_outbox_message`、`t_mq_consume_log`

---

## 4. SDD（Spec-Driven Development，规范驱动开发）说明

本项目采用 **规范驱动开发（SDD）** 协作模式：

1. **架构基线先行**：所有表结构、金额单位（`BIGINT` 分）、Redis Hash Tag Key、Lua 原子脚本、RocketMQ Topic 矩阵、状态机 CAS 转移规则及外部 API 契约均先在 `specs/` 规范文档中冻结。
2. **目录与契约隔离**：`deploy/`（基础设施、SQL、压测与演练）、`specs/`（规范文档）与 `ticket-common/`（统一响应、错误码、Snowflake、Lua、Outbox、OpenFeign 契约）边界清晰，避免跨模块隐式耦合。
3. **验证闭环**：每次变更均通过配置校验、SQL 约束检查、幂等单测、可执行 Fat JAR 打包核验与混沌故障演练脚本验证。

---

## 5. 本地 16GB 启动与部署指南

> **主推拓扑**：**Windows 宿主机 MySQL 8.0 + WSL2 原生 Docker 中间件（4 容器，硬上限 2176MB / ~2.12GB）+ 宿主机 Java 微服务**。
> 默认 `docker compose up -d` **不启动容器版 MySQL**，避免与宿主机 `3306` 端口冲突并再省 `640MB` 内存；如无宿主机 MySQL，仍可通过 `--profile with-mysql` 启动容器版 MySQL。

### 5.1 中间件内存配额预算

| 组件 | 镜像版本 | 端口 | Profile 分组 | `mem_limit` | 关键优化 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| Redis | `redis:7.2-alpine` | `6379` | **默认核心** | `256m` | `maxmemory 256mb`, `volatile-lru`, `appendonly yes` |
| Nacos | `nacos/nacos-server:v2.3.2` | `8848`, `9848` | **默认核心** | `640m` | `MODE=standalone`, `JVM_XMS=256m`, `JVM_XMX=384m`, `JVM_XMN=160m`, 已预置兼容 3.x 的 `NACOS_AUTH_*` 默认项 |
| RocketMQ NameSrv | `apache/rocketmq:5.2.0` | `9876` | **默认核心** | `384m` | `-server -Xms128m -Xmx256m`（压测后从 256m 适度放宽） |
| RocketMQ Broker | `apache/rocketmq:5.2.0` | `10911`, `10909` | **默认核心** | `896m` | `-server -Xms256m -Xmx512m -Xmn192m`, `ASYNC_FLUSH`, `sendMessageThreadPoolNums=32`, 128MB CommitLog |
| **WSL2 默认合计** | **4 个容器** | — | **日常开发** | **`2176m`** | **约 2.12GB 硬上限（修改限额后重跑 `docker compose up -d` 重建生效）** |
| Prometheus | `prom/prometheus:v2.51.0` | `9090` | `observability` | `256m` | 按需启动，通过 `WINDOWS_HOST_IP` 抓取宿主机 `8080~8084` |
| Grafana | `grafana/grafana:10.4.1` | `3000` | `observability` | `256m` | 按需启动，默认账号 `admin / admin123` |
| MySQL（可选） | `mysql:8.0` | `3306` | `with-mysql` | `640m` | `innodb-buffer-pool-size=256M`, `max-connections=300` |

### 5.2 第一步：初始化 Windows 宿主机 MySQL 8.0

确保 Windows 宿主机 MySQL 8.0 服务已启动（端口 `3306`），导入 `deploy\sql\init.sql` 创建 4 个独立数据库、21 张表及种子测试数据。

> **防乱码提醒**：Windows 终端默认代码页常为 GBK，导入时**务必加上 `--default-character-set=utf8mb4`**，否则种子数据中的中文（演出名、票档名、观演人姓名）会出现乱码。

```cmd
:: 方式一：Windows CMD（推荐）
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < D:\sourcecode\ticket-settlement-platform\deploy\sql\init.sql
```

```powershell
# 方式二：Windows PowerShell 5.1（PowerShell 不支持 `<` 输入重定向，改用管道或 cmd /c）
cmd /c "mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < D:\sourcecode\ticket-settlement-platform\deploy\sql\init.sql"
```

也可以在 DataGrip / Navicat / DBeaver 中连接 `127.0.0.1:3306` 后直接打开并执行 `deploy\sql\init.sql`。

**账号密码适配（无需修改 `application.yml`）**：4 个有库微服务均支持环境变量覆盖：
- `MYSQL_HOST`（默认 `127.0.0.1`）、`MYSQL_PORT`（默认 `3306`）
- `MYSQL_USER`（默认 `root`）、`MYSQL_PASSWORD`（默认 `root123456`）

导入后会自动创建业务账号 `ticket_app`（密码 `ticket123456`）并授权四库，也可直接复用你宿主机已有的 `root` 账号密码。

### 5.3 第二步：在 WSL2 中启动原生 Docker 中间件

打开 WSL2 终端（如 Ubuntu），直接引用挂载盘路径 `/mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml`：

```bash
# 校验编排语法
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml config

# 日常开发：仅启动 4 个核心中间件（Redis + Nacos + RocketMQ NameSrv/Broker，硬上限 ~2.12GB）
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml up -d

# 预创建全部 9 个冻结 RocketMQ Topic（内置集群注册就绪等待与失败退出码校验，避免 ~17s 冷启动 BUG-03）
bash /mnt/d/sourcecode/ticket-settlement-platform/deploy/rocketmq/init-topics.sh

# 查看容器健康状态与实时内存占用
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml ps
docker stats --no-stream

# 按需追加启动可观测套件（Prometheus + Grafana，+512MB）
# NAT 模式下动态注入 Windows 宿主机 IP，确保 Prometheus 能抓取宿主机 8080~8084 指标
export WINDOWS_HOST_IP=$(ip route show default | awk '{print $3}')
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml --profile observability up -d

# 可选：若宿主机未安装 MySQL，可显式启用容器版 MySQL（+640MB）
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml --profile with-mysql up -d

# 停止全部服务（保留数据卷）
docker compose -f /mnt/d/sourcecode/ticket-settlement-platform/deploy/docker-compose.yml --profile observability --profile with-mysql down
```

### 5.4 WSL2 与 Windows 宿主机网络互通 & 内存限制避坑

#### 1) 16GB 电脑强烈推荐的 `%USERPROFILE%\.wslconfig`

默认情况下 WSL2 可能占用宿主机一半以上内存（PageCache 不主动归还）。请在 Windows 用户目录创建 `%USERPROFILE%\.wslconfig`：

```ini
[wsl2]
# 限制 WSL2 虚拟机最大内存为 4GB，给宿主机 MySQL、5 个 Java 服务与 IDE 留足空间
memory=4GB
processors=4
swap=1GB
# 默认 NAT 模式下自动把 WSL2 容器端口转发到宿主机 localhost/127.0.0.1
localhostForwarding=true

# Win11 22H2+ 可取消以下两行注释开启镜像网络（宿主机与 WSL2 零摩擦共享 127.0.0.1）
# networkingMode=mirrored
# hostAddressLoopback=true
```

修改后在 Windows PowerShell 执行 `wsl --shutdown` 重启 WSL2 生效。

#### 2) 网络互通排查要点

- **NAT 默认模式（宿主机 Java → WSL2 中间件）**：依托 `localhostForwarding=true`，Windows 宿主机上的 5 个 Java 服务直接连 `127.0.0.1:6379`（Redis）、`127.0.0.1:8848/9848`（Nacos）、`127.0.0.1:9876` 与 `127.0.0.1:10911`（RocketMQ）；[deploy/rocketmq/broker.conf](deploy/rocketmq/broker.conf) 中已固定 `brokerIP1 = 127.0.0.1`，保证宿主机客户端拿到 NameServer 路由后准确回连本地转发端口。
- **NAT 默认模式（WSL2 Prometheus → 宿主机 Java）**：容器内 `host.docker.internal` 通过 `extra_hosts: "host.docker.internal:${WINDOWS_HOST_IP:-host-gateway}"` 映射。启动 Prometheus 前执行 `export WINDOWS_HOST_IP=$(ip route show default | awk '{print $3}')` 即可直连宿主机 `8080~8084` 的 `/actuator/prometheus`（同时注意 Windows 防火墙放行 WSL 子网或仅限专用网络访问 8080~8084）。
- **Win11 镜像网络模式（`networkingMode=mirrored` + `hostAddressLoopback=true`）**：宿主机与 WSL2 直接共享 `127.0.0.1`，无需额外计算 `WINDOWS_HOST_IP`，宿主机 Java 与 WSL2 容器双向 `127.0.0.1` 零摩擦互通。
- **换行符提醒**：`deploy/docker-compose.yml`、`deploy/rocketmq/broker.conf`、`deploy/rocketmq/init-topics.sh`、`deploy/prometheus/prometheus.yml` 均已保存为 **LF** 换行符，切勿用记事本等工具转存为 CRLF，否则挂载或运行在 Linux/WSL2 下会报错。
- **Nacos 3.x / RocketMQ 5.3.4 兼容提示**：
  - 若使用已缓存的 `nacos/nacos-server:v3.0.3` 镜像，`docker-compose.yml` 已预置 `NACOS_AUTH_TOKEN` / `NACOS_AUTH_IDENTITY_KEY` / `NACOS_AUTH_IDENTITY_VALUE` 默认值；但 Nacos 3.x 移除了 v1 readiness 接口（返回 `410 Gone`），请将健康检查调整为 TCP 端口检测或 v3 接口。
  - 若使用已缓存的 `apache/rocketmq:5.3.4` 镜像，请将 `rmqbroker` 的挂载目标路径由 `/home/rocketmq/rocketmq-5.2.0/conf/broker.conf` 调整为 `/home/rocketmq/rocketmq-5.3.4/conf/broker.conf`。

### 5.5 第三步：在 Windows 宿主机启动 5 个微服务

16GB 开发机同时运行 5 个 Spring Boot 3 微服务时，统一推荐限制堆内存：

```text
-Xms128m -Xmx256m -XX:MetaspaceSize=96m -XX:MaxMetaspaceSize=160m -XX:+UseG1GC -XX:+HeapDumpOnOutOfMemoryError -Dfile.encoding=UTF-8
```

5 个服务最大堆内存合计仅 `1.25GB`。在 **Windows PowerShell** 中传入宿主机 MySQL 凭据并启动（可在 5 个终端窗口分别运行，或在 IDEA 的 Run Configuration 中配置相同的 VM options 与 Environment variables）：

```powershell
# 设置宿主机 MySQL 连接凭据（按本机实际账号密码修改）
$env:MYSQL_USER = 'root'
$env:MYSQL_PASSWORD = '你的宿主机MySQL密码'
$env:JAVA_HOME = 'D:\jdks\openjdk-22.0.2'
$jvm = @('-Xms128m', '-Xmx256m', '-XX:MetaspaceSize=96m', '-XX:MaxMetaspaceSize=160m', '-XX:+UseG1GC', '-Dfile.encoding=UTF-8')

# 1. ticket-user-notify (:8081)
java @jvm -jar D:\sourcecode\ticket-settlement-platform\ticket-user-notify\target\ticket-user-notify-1.0.0-SNAPSHOT.jar
# 2. ticket-inventory (:8082)
java @jvm -jar D:\sourcecode\ticket-settlement-platform\ticket-inventory\target\ticket-inventory-1.0.0-SNAPSHOT.jar
# 3. ticket-order (:8083)
java @jvm -jar D:\sourcecode\ticket-settlement-platform\ticket-order\target\ticket-order-1.0.0-SNAPSHOT.jar
# 4. ticket-payment-ledger (:8084)
java @jvm -jar D:\sourcecode\ticket-settlement-platform\ticket-payment-ledger\target\ticket-payment-ledger-1.0.0-SNAPSHOT.jar
# 5. ticket-gateway (:8080)
java @jvm -jar D:\sourcecode\ticket-settlement-platform\ticket-gateway\target\ticket-gateway-1.0.0-SNAPSHOT.jar
```

> 若还未构建 Fat JAR，可先在仓库根目录执行 `mvn clean test package -B` 生成 5 个可执行 JAR（均包含 `Spring-Boot-Version: 3.2.5`）。

### 5.6 开箱即用种子测试数据

`deploy/sql/init.sql` 导入后包含以下测试数据：

- **测试用户**：`user_id = 10001 ~ 10005`（手机号 `13800000001 ~ 13800000005`，演示登录密码均为 `secret`）
- **实名观演人**：`holder_id = 50001 ~ 50006`（`id_card_hash` 采用 `SHA-256(idCard + 'ticket-salt-2026')` 计算）
- **热门演唱会场次**：`event_id = 1001`（`2026 星海巡回演唱会 · 上海站`，单人限购 `2` 张，状态 `2:售票中`）
- **票档与 16 分桶初始库存**：
  - `tier_id = 2001`：`看台380`（单价 `38000` 分），总库存 `1600` 张 → `bucket_no = 0..15` 每桶 `100` 张
  - `tier_id = 2002`：`内场1280`（单价 `128000` 分），总库存 `320` 张 → `bucket_no = 0..15` 每桶 `20` 张

---

## 6. 压测与混沌故障演练手册

### 6.1 k6 渐进式压测（含 2,000 压测账号扩容）

默认 `init.sql` 仅预置 5 个演示账号（单人限购 2 张，合计 10 张）。执行高并发压测前，先按需导入 [deploy/sql/seed_loadtest_users.sql](deploy/sql/seed_loadtest_users.sql)（通过 MySQL 8 `WITH RECURSIVE` CTE 扩容至 `2,000` 个用户 `13800000001~13800002000` / 密码 `secret` 与对应观演人 `50001~52001`）：

```cmd
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < D:\sourcecode\ticket-settlement-platform\deploy\sql\seed_loadtest_users.sql
```

压测脚本默认在 `setup()` 中按 `-e USER_POOL_SIZE` 批量登录获取 JWT 池，并按 VU 独立绑定专属账号/观演人（避免同用户并发覆写防刷令牌 `10006`），默认开启 `FETCH_GRAB_TOKEN=true`，严格对齐 `specs/02` 错误码（`0 / 20005 / 30001 / 30002 / 10006 / 40100 / 42900`）：

```powershell
# V1 基线：单桶 MySQL 同步扣库存建单
k6 run -e BASE_URL=http://127.0.0.1:8080 -e EVENT_ID=1001 -e TIER_ID=2001 -e USER_POOL_SIZE=200 -e VUS=100 -e DURATION=30s deploy\k6\v1_baseline_grab.js

# V2 架构升级：16 分桶 + Redis Lua + RocketMQ 事务消息异步建单
k6 run -e BASE_URL=http://127.0.0.1:8080 -e EVENT_ID=1001 -e TIER_ID=2001 -e USER_POOL_SIZE=1600 -e TARGET_RPS=3000 -e DURATION=60s deploy\k6\v2_high_concurrency_grab.js

# 自定义 JWT 联调（可选覆盖）
k6 run -e JWT_TOKEN="<your-jwt>" -e HOLDER_ID=50001 deploy\k6\v2_high_concurrency_grab.js
```

### 6.2 混沌故障演练 (`deploy/k6/chaos_drills.ps1`)

兼容 Windows PowerShell 5.1 与 PowerShell 7+，支持 `-DryRun` 预检模式（`X-Trace-Id` 为纯字母数字，匹配网关校验规则）：

```powershell
# 预检模式（只打印计划请求，不触发副作用）
.\deploy\k6\chaos_drills.ps1 -Drill All -OrderNo ORD202612180001 -PayNo PAY202612180001 -AmountFen 38000 -DryRun

# 演练 1：10 次并发重复支付回调风暴（验证幂等与复式账本唯一分录）
.\deploy\k6\chaos_drills.ps1 -Drill DuplicateCallback -OrderNo ORD202612180001 -PayNo PAY202612180001 -AmountFen 38000

# 演练 2：超时关单后延迟支付回调触发自动冲正退款（默认 delaySeconds=910）
.\deploy\k6\chaos_drills.ps1 -Drill LatePayConflict -OrderNo ORD202612180002 -PayNo PAY202612180002 -AmountFen 38000 -DelaySeconds 910

# 演练 3：模拟渠道掉单（仅写渠道账单）后触发离线对账自愈
.\deploy\k6\chaos_drills.ps1 -Drill ReconcileSelfHeal -OrderNo ORD202612180003 -PayNo PAY202612180003 -AmountFen 38000 -BillDate (Get-Date -Format 'yyyy-MM-dd')
```

---

## 7. 目录结构

```text
ticket-settlement-platform/
├── deploy/
│   ├── docker-compose.yml            # WSL2 轻量化编排 (默认 4 容器 ~2.12GB; with-mysql / observability 按需)
│   ├── rocketmq/
│   │   ├── broker.conf               # RocketMQ Broker 轻量化配置 (LF, send 线程=32, brokerIP1=127.0.0.1)
│   │   └── init-topics.sh            # 预创建 9 个冻结 Topic (含集群就绪等待与失败校验, LF)
│   ├── prometheus/
│   │   └── prometheus.yml            # 抓取 host.docker.internal:8080~8084 /actuator/prometheus (LF)
│   ├── sql/
│   │   ├── init.sql                  # 四库 21 表建表 DDL + 种子测试数据 (已验证 secret BCrypt)
│   │   └── seed_loadtest_users.sql   # 按需扩容 2,000 压测用户与观演人 CTE 脚本
│   └── k6/
│       ├── v1_baseline_grab.js       # V1 单桶基线压测脚本
│       ├── v2_high_concurrency_grab.js # V2 16分桶异步高并发压测脚本
│       └── chaos_drills.ps1          # 三场金融级混沌故障演练脚本
└── README.md
```
