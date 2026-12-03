# 秒杀受理、留存与丢失 Redis 后的恢复

## 日常运行

消费和补偿都使用 `lock:order:<用户ID>:<券ID>`。同一用户购买不同活动的券时，各自处理各自的订单。从只按用户加锁的旧版本升级时，应先停止旧消费者，再启动新消费者，避免两种锁名同时处理同一笔业务。已有的 Stream 消息包含用户和券号，可由新消费者继续处理。

接口在 Redis Lua 成功预扣并登记消息后，向 MySQL 的 `tb_seckill_receipt` 写入订单号、券号和用户，再返回受理。库存不足等业务拒绝仍由 Redis 直接返回。数据库提交失败、连接中断或 HTTP 超时时，客户端应走按券找回接口，用原订单号查状态。Lua 已成功、MySQL 还未保存凭据且应用和 Redis 同时丢失时，尚未得到受理确认的请求可能消失。MySQL 保留了已确认的凭据后，冷恢复才有独立的数据来源。完整 Redis 中的老 Pending 消息由新版消费者处理时也会补记凭据。

消费者将订单与条件扣库存放在同一事务，并与失败决定共用凭据行锁。补偿前先确认数据库无订单并保存失败原因，再回补 Redis。MySQL 暂不可用时，消息保留在 Pending，恢复后再决定结果。按券找回和状态查询可在 Redis 的关联键为空时按当前登录用户回查 MySQL。应用正常运行仍需 Redis 提供登录会话等能力。

`stream.orders` 的定时清理默认每秒执行一次。在项目独占的消费组 `g1` 内，清理边界为最早的 Pending 记录，当前没有 Pending 时取已投递的末条记录。脚本原子读取边界并近似裁剪更早的完整节点，每次最多考察 2,000 条记录，遇到额外的消费组就跳过。单实例的理论清理上限约为每秒 2,000 条，实际取决于调度延迟和节点大小。未读、待确认和边界记录得到保留。最旧的 Pending 长期得不到处理时，流会继续增长，应先处理阻塞记录。失败流 `stream.orders.dlq` 有独立长度上限。数据库按订单保留受理凭据，可用于核对补偿后的失败与后续重新下单的不同编号。

## 停写维护和恢复

适用于 MySQL 完整、Redis 中的秒杀数据已丢失或回滚，需要从 MySQL 重建的情况。恢复脚本在一个 MySQL 事务中补单和扣库存。执行前确认使用 MySQL 8.0.16 或更高版本（支持强制 CHECK 约束），数据库已包含 V9，并且订单表存在唯一索引 `uk_order_user_voucher(user_id, voucher_id)`。请保留 MySQL 和现存 Redis 备份。已有库按迁移顺序升级。老版本应先停止接单并排空消息，再完成升级。V9 之前已经随 Redis 丢失、也未落库的订单缺乏可恢复凭据。

1. 在所有实例关闭外部入口，停止所有 CitySeek 应用和其他订单写入者。单机 Compose 可运行 `docker compose stop web app`，保留 mysql 和 redis 服务。
2. 核对目标库，并用 MySQL 的批处理模式运行仓库脚本。以下为项目根目录 PowerShell 命令，须使用遇到 SQL 错误会退出的客户端。

```powershell
Get-Content -Raw src/main/resources/db/recovery/recover_seckill_receipts.sql | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"'
if ($LASTEXITCODE -ne 0) { throw '订单恢复事务失败，保留停写并核对库存和凭据。' }
```

3. 核对返回的 `recovered_orders`。脚本跳过已补偿凭据和已按用户与券落库的订单，仅按尚待恢复的笔数扣数据库库存。目标券缺失、剩余库存不足、主键冲突或同一用户同一券有多条未完成凭据时，数据库约束会终止批处理。检查原始订单与凭据再决定，避免盲目重放。成功后可重复运行，第二次应返回 0。
4. 让应用连接到**秒杀数据为空**的 Redis，再恢复默认启动初始化（`REDIS_INITIALIZE_CACHE=true`）。保留旧 Redis 备份，使用干净实例或从备份重建并单独清理陈旧的秒杀派生数据。若整个 Redis 已丢失，登录会话、Feed、签到等其他数据按各自备份策略处理。本步骤只恢复秒杀数据。旧 AOF 仍保有库存、购买标记、状态、消息或重试键时不能直接切流，启动器为保护在线预扣不会覆盖已有库存。用 Redis 的 SCAN 检查 `seckill:*` 和 `stream.orders*` 均无残留。保持停止接单直至恢复完成。
5. 启动后端，等 readiness 返回 UP，抽样比较 MySQL 的 `tb_seckill_voucher.stock` 与 Redis 的 `seckill:stock:{券号}`，并以原用户重新登录查询原订单号。确认两侧库存和用户已购标记后开放入口。默认 Compose 可依次运行 `docker compose up -d --wait app` 和 `docker compose up -d --wait web`。

## 人工核对失败单

查看 `stream.orders.dlq` 的 `originalRecordId`、`orderId`、`userId`、`voucherId`、`compensated`，与以下查询核对。将占位符绑定为实际订单号：

```sql
SELECT r.order_id, r.user_id, r.voucher_id, r.failure_reason,
       o.id AS persisted_order, v.stock AS db_remaining
FROM tb_seckill_receipt r
LEFT JOIN tb_voucher_order o
    ON o.user_id = r.user_id AND o.voucher_id = r.voucher_id
LEFT JOIN tb_seckill_voucher v ON v.voucher_id = r.voucher_id
WHERE r.order_id = ?;
```

一个失败订单与后来同一人同一券的成功订单可能同时存在。用各自的编号核对，已补偿的失败单保持失败。身份不完整的死信要先核实实际买家和券号。恢复脚本不会从不完整消息推断身份或凭空回补库存。
