# 校园实验室设备预约系统 · 完整跟练版

保留前 28 步的账号、设备、普通预约和 Redis 练习。后续实现了热门时段预热、Lua 预占、RocketMQ 事务消息与回查、Outbox 发布、站内通知、签到和超时补偿。接口通过 Swagger 操作。

## 本机运行

在 Windows PowerShell 中执行。需要 JDK 17、Maven、MySQL 8 和安装了 Redis 6.2 或以上版本的 WSL Ubuntu-22.04。

```powershell
Set-Location D:\lab-device-booking-practice
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/Start-Local.ps1
```

打开 [Swagger](http://127.0.0.1:18082/swagger-ui/index.html)。练习库名为 `campus_lab_booking_practice`，端口为 MySQL `13306`、Redis `16380`、RocketMQ NameServer `19876`、Broker `10931`。启动脚本可复用同机完整参考版的 MySQL 数据目录和 RocketMQ 发布包。跟练版使用独立数据库、Redis 键前缀和 MQ Topic。

管理员用户名是 `lab-practice-admin`。首次由启动脚本生成本地密码，下面的命令可在自己的终端查看。登录成功后把返回的 `token` 填进 Swagger 的 **Authorize**。普通学生可直接注册。

```powershell
(Get-Content .runtime/app.env.json -Raw | ConvertFrom-Json).LAB_PRACTICE_ADMIN_PASSWORD
```

在 IDEA 运行 `BookingPracticeApplication` 时，启动参数 `--lab.mq.enabled=true` 开启 RocketMQ 链路。需要先运行启动脚本的 `-ServicesOnly` 模式。默认直接运行 IDEA 时可练习普通预约和缓存，完整启动脚本会开启 MQ 和相关定时任务。

## 走一单预约

1. 管理员登录，调用 `POST /api/admin/devices` 创建设备，或者使用设备 `1`。旧版设备写接口 `/api/devices` 也可以继续用。
2. 调用 `POST /api/admin/slots` 建时段。`opensAt`、`startsAt`、`endsAt` 用 Unix 毫秒，按 `opensAt <= startsAt < endsAt` 填值。`mode` 为 `NORMAL` 或 `HOT`，`capacity` 为总名额，`checkInGraceMs` 为签到宽限毫秒数。热门时段在开放前调用 `POST /api/admin/slots/{id}/warm` 预热。
3. 学生登录，开放后调用 `POST /api/slots/{slotId}/bookings`。热门时段需要 UUID 格式的 `Idempotency-Key`。同一次重试复用同一个键。普通预约成功返回 `200 CONFIRMED`，热门预约受理返回 `202 PENDING`。
4. 通过 `GET /api/slots/{slotId}/requests/{requestId}` 查最终结果。有 `bookingId` 后可用 `POST /api/bookings/{bookingId}/cancel` 取消，或在签到窗口用 `POST /api/bookings/{bookingId}/check-in` 签到。`GET /api/notifications` 查看通知。

## 代码入口

| 路径 | 作用 |
|---|---|
| `service/BookingService.java` 和 `flow/ReservationService.java` | 预约接口和返回值兼容、普通与热门路由、本人进度查询 |
| `flow/SlotCatalog.java` | 建时段、检测同设备时段重叠、在事务提交后发布时段配置 |
| `flow/HotStock.java` 和 `resources/lua/` | Java 执行 Lua。依次处理预热、检查幂等与一人一单、预占和结果推进 |
| `flow/RocketBooking.java` | 发送半消息、Redis Lua 本地事务、Broker 回查、异步消费与结果发布 |
| `flow/BookingTransactions.java` 和 `mapper/BookingMapper.java` | 锁定时段，按请求 ID 幂等确认，防超卖，写预约、账本和 Outbox |
| `flow/BookingJobs.java` | 重试 Outbox、清理迟迟未确认的预占、释放未签到预约 |
| `resources/schema.sql` 和 `store/PracticeSchemaUpgrade.java` | 初始化新库及逐项升级已有练习库。旧时段按普通模式迁移 |

运行环境以单个应用实例为基线。Redis 使用 AOF 和 `noeviction`。热门时段遇到未预热或 Redis 不可用会返回 `503`。曾开放的热点若丢失 Redis 状态，恢复前需核对 MySQL 和消息账本。旧预约没有签到期限时保留已有状态，新预约进入签到超时处理。

## 验收和重启

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/Stop-Local.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/Start-Local.ps1 -Experiments -Rebuild
$env:PYTHONIOENCODING = 'utf-8'
py -3.12 -u scripts/experiment.py --redis-restart
```

实验脚本用独立测试账号和设备，报告输出到 `reports/local-experiment.json`。故障注入接口需要以 `-Experiments` 启动并使用管理员登录。`--redis-restart` 会重启实验端口 `16380`，脚本在重启前校验其数据目录。停止脚本只停止跟练应用进程，Redis、MySQL 和 Broker 可以继续供练习使用。

服务可用后，可另外用 `mvn '-Dtest=*IT' test` 运行 Redis、MySQL、JWT 与缓存事务的集成测试。
