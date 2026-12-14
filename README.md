# Campus Lab Booking · 高并发校园实验室设备预约系统

基于 **Java 17 + Spring Boot 3.5 + MySQL 8 + MyBatis-Plus + Redis Lua + RocketMQ 5 + Prometheus + Docker** 构建的实验室设备预约后端系统。

项目围绕校园大型精密仪器放号抢占的真实业务痛点，完整落地了 **冷热时段分流、Redis Lua 原子预占与前置快拒、RocketMQ 事务消息与半消息回查、Outbox `FOR UPDATE SKIP LOCKED` 最终一致发布与死信重放、令牌桶防刷限流、Redis-MySQL 对账修复、缓存防穿透/击穿/雪崩以及全链路可观测性**，并配套可一键复现的故障注入验收与压测脚本。

---

## 一、核心架构与链路

### 1. 系统整体架构

```mermaid
flowchart LR
    Client["学生 / 管理员客户端"] --> Trace["TraceIdFilter (MDC)"]
    Trace --> Sec["Spring Security (Stateless JWT)"]
    Sec --> RL["@RateLimit AOP (Redis Lua 令牌桶)"]
    RL --> Router{"时段模式分流<br/>SlotCatalog Read-Through"}

    Router -- "NORMAL 普通时段" --> DBTx["MySQL 同步事务<br/>requestId 幂等 + remain_quota > 0<br/>+ uk_active_booking 兜底"]
    Router -- "HOT 热门时段" --> Pre["precheck.lua 只读前置快拒<br/>幂等命中 / 未预热503 / 售罄409"]

    Pre -- "ALLOW" --> RMQTx["RocketMQ TransactionMQProducer<br/>1. 发半消息 (Half Message)"]
    RMQTx -- "2. 本地事务" --> ReserveLua["reserve.lua 原子预占<br/>窗口 / 一人一单 / DECR / PENDING"]
    ReserveLua -- "3. Commit / Rollback / CheckBack" --> Broker["RocketMQ Broker"]

    Broker -- "异步消费确认" --> ConfirmConsumer["Confirm Consumer<br/>(幂等落库 + 异常分类/死信落表)"]
    ConfirmConsumer --> DBTx

    DBTx -- "同事务写入" --> Outbox["lab_outbox 表"]
    Outbox -- "SKIP LOCKED 租约认领<br/>指数退避 / 超限转 DEAD" --> Job["BookingJobs 调度发布"]
    Job --> ResultTopic["RocketMQ Result Topic"]
    ResultTopic --> ResultConsumer["Result Consumer"]
    ResultConsumer --> ApplyLua["apply-result.lua<br/>推进状态 / 幂等归还库存"]
    ResultConsumer --> Notice["lab_notice 站内通知"]

    App["Actuator / Prometheus"] -. "指标抓取" .-> Prom["Prometheus"]
```

### 2. 预约状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING : 热门时段 Lua 预占 (HTTP 202)
    [*] --> CONFIRMED : 普通时段 MySQL 同步确认 (HTTP 200)
    PENDING --> CONFIRMED : MQ 消费落库确认
    PENDING --> FAILED : 孤立预占超时补偿 (PENDING_TIMEOUT)
    CONFIRMED --> CHECKED_IN : 签到窗口内签到
    CONFIRMED --> CANCELLED : 用户主动取消 (归还名额)
    CONFIRMED --> NO_SHOW : 超时未签到调度释放 (归还名额)
    FAILED --> [*]
    CHECKED_IN --> [*]
    CANCELLED --> [*]
    NO_SHOW --> [*]
```

---

## 二、核心技术亮点

| 维度 | 核心设计 | 关键源码 |
|---|---|---|
| **冷热时段分流与多实例路由** | 普通时段走 MySQL 同步事务；热门时段走 Redis 异步预占返回 `202 PENDING`；未预热或 Redis 故障时热门快速拒绝 `503`、普通时段无感降级。`SlotCatalog` 支持本地缓存 + DB Read-Through 回源，兼容多实例部署。 | `ReservationService.java`<br/>`SlotCatalog.java` |
| **前置只读快拒 + Lua 原子预占** | 发半消息前先经 `precheck.lua` 单次 RTT 拦截幂等重放、未预热、未开放、已预约与售罄流量，避免 88%~97% 无效流量打穿 Broker；`reserve.lua` 写前校验 Key 类型并使用 `{slotId}` Hash Tag 兼容 Cluster，且不为业务拒绝写入长 TTL 垃圾 Key。 | `precheck.lua`<br/>`reserve.lua`<br/>`HotStock.java` |
| **RocketMQ 事务消息 + 消费死信** | 采用半消息 + Lua 本地预占 + Commit/Rollback + Broker 按 `requestId` 回查 Redis，解决 Redis 预占与 MQ 投递一致性；消费端按 `reconsumeTimes` 与异常类型区分可重试/不可重试异常，超限自动持久化至 `lab_dead_letter`。 | `RocketBooking.java` |
| **MySQL 幂等防超卖与无外键优化** | 遵循高并发规范不建物理外键，规避父表隐式共享锁与死锁；以 `lab_request` 唯一账本幂等 + `remain_quota > 0` 条件更新 + 生成列 `active_user_id` 唯一约束 `uk_active_booking(slot_id, active_user_id)` 三重兜底。 | `schema.sql`<br/>`BookingTransactions.java`<br/>`BookingMapper.java` |
| **Outbox 多实例安全发布与死信重放** | 同 MySQL 事务写业务终态与 `lab_outbox`；后台通过短事务 `FOR UPDATE SKIP LOCKED` + 租约字段认领批次，在事务外发送 MQ 避免长事务占连接池；失败指数退避，超限转 `DEAD` 支持管理员手工重放。 | `BookingJobs.java`<br/>`AdminOpsController.java` |
| **防刷限流、对账修复与缓存加固** | 自定义 `@RateLimit` + Redis Lua 令牌桶限流（超限 `429`）；提供管理员热时段 Redis-MySQL 对账与重建修复接口；设备详情缓存集成空值防穿透、随机 TTL 抖动防雪崩、细粒度单飞互斥防击穿与 `AFTER_COMMIT` 精准失效。 | `RateLimitAspect.java`<br/>`HotReconcileService.java`<br/>`DeviceCache.java` |
| **全链路可观测性** | `TraceIdFilter` 自动维护 `X-Trace-Id` 与 SLF4J MDC，并经 RocketMQ UserProperty 透传至消费端日志；接入 `Actuator + Micrometer + Prometheus` 暴露请求量、前置快拒量、确认耗时直方图、Outbox 积压/死信 Gauge。 | `TraceIdFilter.java`<br/>`BookingMetrics.java` |

---

## 三、实测验证与性能优化对比

基于项目内置全链路故障注入与长连接压测脚本 `scripts/experiment.py`（本机单机环境，MySQL 8 + Redis AOF + RocketMQ `SYNC_FLUSH` 同步刷盘），完整跑通 **13 项端到端场景** 与 **23 组单元/集成测试（18 Unit + 5 IT，0 失败）**：

### 1. 改造前后并发性能对比

| 压测场景 | 指标 | 改造前基线 | 改造后（冷启动首轮） | 改造后（JVM 稳态） | 优化幅度 |
|---|---|---:|---:|---:|---|
| 普通时段 (100 并发 / 20 名额) | `submitP95Ms` | 1605.21 ms | 799.79 ms | 431.63 ~ 577.83 ms | **延迟降 64% ~ 73%** |
| 热门时段 (100 并发 / 20 名额) | `submitP95Ms` | 956.41 ms | 537.96 ms | **62.56 ms** | **延迟降 93.5%** |
| 热门时段 (100 并发 / 20 名额) | `confirmedP95Ms` | 1292.02 ms | 775.56 ms | **301.40 ms** | **确认延迟降 76.7%** |
| 热门加压 (300 并发 / 30 名额) | `submitP95Ms` / QPS | — | 217.35 ms / 1304 QPS | **134.41 ms / 2098 QPS** | **0 超卖 / MySQL 仅写 30 行** |
| 热门加压 (300 并发 / 30 名额) | MQ 前置快拒拦截率 | 0% | 87.8% (237/270) | **97.0% (262/270)** | **大幅削减无效半消息 RPC** |

### 2. 已通过的 13 项端到端可靠性验证

- `cache`：首读回源、缓存命中、空值防穿透、`AFTER_COMMIT` 修改失效全部精确匹配。
- `normal` / `hot` / `hotStress`：100 与 300 并发下精确确认 20 / 30 单，MySQL 与 Redis 余量严格归零，0 超卖 0 重复。
- `rocketmq`：注入 `TRANSACTION_UNKNOWN` 验证 Broker 真实回查提交；注入 `CONSUMER_RETRY` 验证消费幂等；注入 `OUTBOX_FAIL` 与 `REPUBLISH_RELEASE` 验证退避重试与重复释放只回补一次库存。
- `outboxDeadReplay`：注入持续故障触发 Outbox 达最大重试上限转 `DEAD`，解除故障后调用管理员重放接口成功投递并送达通知。
- `reconcile`：人为篡改 Redis 库存后调用 `/reconcile` 检出 `REDIS_MYSQL_DRIFT`，调用 `/reconcile/repair` 重建恢复 `CONSISTENT`。
- `rateLimit`：单用户突发 18 次请求，令牌桶精准拦截返回 HTTP `429`。
- `observability`：校验 `X-Trace-Id` 响应头及 `/actuator/prometheus` 全部自定义业务指标。
- `boundaries` / `pendingCompensation` / `attendance` / `redisOutage`：验证未预热 `503`、重复取消幂等、孤立预占 `PENDING_TIMEOUT` 补偿、超时未签到 `NO_SHOW` 释放与替补签到、以及真实 `redis-cli SHUTDOWN` 断连快拒与 AOF 重启恢复。

---

## 四、快速启动

### 方式一：Docker Compose 一键编排（推荐）

```bash
docker compose up -d --build
```

启动后服务端口：
- 应用 & Swagger UI：`http://127.0.0.1:18082/swagger-ui/index.html`
- Prometheus 指标端点：`http://127.0.0.1:18082/actuator/prometheus`
- Prometheus UI：`http://127.0.0.1:19090`
- MySQL `13306` / Redis `16380` / RocketMQ NameServer `19876`

### 方式二：Windows 本机 + WSL 一键启动与验收

前置依赖：JDK 17、Maven 3.9+、MySQL 8、WSL Ubuntu-22.04（Redis 6.2+）、Python 3.12。

```powershell
# 1. 一键启动 MySQL / Redis / RocketMQ 并构建启动应用（开启实验路由）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/Start-Local.ps1 -Experiments -Rebuild

# 2. 运行全部 13 项端到端验收实验与 300 并发压测（报告输出至 reports/local-experiment.json）
$env:PYTHONIOENCODING = 'utf-8'
py -3.12 -u scripts/experiment.py --redis-restart

# 3. 运行 18 个纯内存单元测试（零外部依赖）或全部 23 个单元+集成测试
mvn test
mvn "-Dtest=*Test,*IT" test

# 4. 停止应用
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/Stop-Local.ps1
```

---

## 五、核心接口一览

| 角色 | 方法与路径 | 说明 |
|---|---|---|
| 公共 | `POST /api/auth/register` / `POST /api/auth/login` | 学生注册 / 登录签发 JWT |
| 公共 | `GET /api/devices` / `GET /api/devices/{id}` / `GET /api/devices/{id}/slots` | 查询设备列表、缓存详情、可预约时段 |
| 学生 | `POST /api/slots/{slotId}/bookings` | 提交预约（携带 `Idempotency-Key` UUID，支持限流与冷热分流） |
| 学生 | `GET /api/slots/{slotId}/requests/{requestId}` | 查询预约请求处理进度/终态 |
| 学生 | `GET /api/bookings/me?page=1&size=20` | 分页查询个人预约记录 |
| 学生 | `POST /api/bookings/{bookingId}/cancel` / `check-in` | 取消预约归还名额 / 窗口内签到 |
| 学生 | `GET /api/notifications` | 查看预约结果站内通知 |
| 管理员 | `POST /api/admin/slots` / `POST /api/admin/slots/{id}/warm` | 创建时段 / 预热热门库存 |
| 管理员 | `GET /api/admin/slots/{id}/reconcile` / `POST .../reconcile/repair` | 热门时段 Redis-MySQL 对账检测与重建修复 |
| 管理员 | `GET /api/admin/outbox/dead` / `POST /api/admin/outbox/{id}/replay` | 查看与手工重放 Outbox 死信事件 |
| 管理员 | `GET /api/admin/dlq` | 查看 RocketMQ 消费死信落库记录 |
| 运维 | `GET /api/health` / `GET /actuator/prometheus` | 就绪探针 / Prometheus 指标暴露 |
