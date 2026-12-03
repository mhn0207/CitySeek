# 2026-12-03 CitySeek 工作区验证

基线为 `perf/seckill-consumers` 的 `3d9d038` 加本次工作区改动。包含 V8、V9、V10 迁移、持久化受理凭据和缓存失效重试。测试副本与源码包中 230 个源码、网页、演示和构建输入逐文件一致。本报告对应的输入摘要为 `b0824643181f264bd5455168d3f346f9291fd5797da1c140036d1f261ac0e376`。

## 自动化回归

Windows、JDK 17.0.19、Maven 3.9.14，执行 `mvn -B -ntp clean test`。共 73 项通过，失败、错误与跳过均为 0。其中 38 项由 Testcontainers 启动 MySQL 8.0.36、Redis 7.2。Node 24 执行仓库的 10 项前端测试，全部通过。

| 真实依赖测试类 | 通过数 |
| --- | ---: |
| AuthorizationIntegrationTest | 5 |
| BlogLikesIntegrationTest | 2 |
| FeedOutboxIntegrationTest | 1 |
| OutboxLeaseIntegrationTest | 2 |
| ShopGeoIntegrationTest | 18 |
| UploadOwnershipIntegrationTest | 2 |
| VoucherOrderReliabilityIntegrationTest | 8 |

## 交付和升级

- 在独立 Compose 空卷用 README 的本机模式构建。MySQL 8.4、Redis 7.4、Spring Boot 与 Nginx 四个服务通过健康检查。
- 演示脚本通过 Nginx 完成管理员发券、普通用户下单和订单找回。库存 2，重复请求被拒，同一用户落库 1 单，MySQL 和 Redis 剩余各 1。
- 使用独立 Chrome 配置和另一普通用户，通过登录页填入本机验证码、勾选协议、打开商铺详情并点击抢购，页面展示订单成功。
- 将 `168448d` 和 `3d9d038` 的初始化 SQL 各导入一个临时数据库，分别执行 V2～V10、V8～V10。两条升级路径均保留原有 14 家商铺和 4 个用户，按字段顺序核对 V8 索引，并与同配置新库比对 V9、V10 表定义。
- 冷恢复集成用例在应用服务已返回受理号且订单尚未落库时清空测试 Redis，停写执行两次恢复 SQL，再由启动初始化恢复派生数据。验证仅产生一单、库存一致、旧失败单仍可查。适用前提见[秒杀恢复说明](../SECKILL_RECOVERY.md)。

## 当前版本单轮压测

在 Docker 可用、JDK 17 和 Maven 已配置的 PowerShell 中，从项目根目录执行：

```powershell
mvn -B -ntp '-Dtest=VoucherSeckillLoadIT' '-Dload.requests=500' '-Dload.stock=200' '-Dload.concurrency=100' '-Dapp.redis.stream-consumer-concurrency=4' '-Dapp.redis.pending-min-idle=30s' '-Dapp.redis.pending-recovery-interval=5s' test
```

Windows 客户端直连 Spring Boot 随机端口。500 个请求、100 并发、4 个消费者、200 张券。受理、MySQL 落库、Redis 成功状态均为 200，两侧库存归零，传输错误为 0。全部请求的 HTTP P95 为 2659.34 ms。仅统计受理订单，从发出请求至数据库首次可见的 P95 为 6749.9843 ms，至成功状态首次可见的 P95 为 6751.4442 ms。两项可见时间包含观测线程的轮询与查询开销。 [逐项压测输出](2026-12-03-receipt-load.md)

2026-11-25 的四轮消费者对照使用 `58923ec`，当时受理路径尚未增加同步 MySQL 写入。两代版本分别保留测量结果。 [历史报告与复现步骤](2026-11-25-compose-benchmark.md)
