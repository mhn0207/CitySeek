# CitySeek V12 工作区验证

测试对象为 `perf/seckill-consumers` 分支 `3d9d038` 上包含 V8～V12 的工作区。独立副本的 233 个源码、前端、脚本和构建输入与交付工作区逐文件核对，SHA-256 摘要为 `336e29866a816d6ecb01fc35c98e435828696bc4bbb750e2e34b03255aa17eda`。

## 全量回归与演示

- Windows、JDK 17、Maven 3.9.14。执行 `mvn -B -ntp clean test`，共 78 项通过，失败、错误、跳过均为 0。其中 42 项由 Testcontainers 启动 MySQL 8.0.36 和 Redis 7.2。
- 执行 `node --test "src/test/web/*.test.*"`，10 项通过，零跳过。
- 从新建的独立 Docker Compose 项目和空卷启动，MySQL、Redis、Spring Boot 与 Nginx 四项健康检查通过。经 Nginx 完成管理员发券、普通用户抢购、按券找回及重复拒绝，1 笔订单落库，两侧各剩 1 张券。 [演示步骤](../../README.md#从空库演示秒杀)

| 容器测试类 | 通过数 |
| --- | ---: |
| AuthorizationIntegrationTest | 6 |
| BlogLikesIntegrationTest | 2 |
| FeedOutboxIntegrationTest | 2 |
| OutboxLeaseIntegrationTest | 2 |
| ShopGeoIntegrationTest | 18 |
| UploadOwnershipIntegrationTest | 4 |
| VoucherOrderReliabilityIntegrationTest | 8 |

## 四项修复的验收证据

- 同一事务中的关注和取关分别回滚，既有 Redis 集合含过期关系时，“是否关注”和“共同关注”仍与已提交的 MySQL 记录一致。 [关注集成测试](../../src/test/java/com/cityseek/integration/FeedOutboxIntegrationTest.java)
- 用实际登录签发的管理员会话访问管理接口，更新数据库角色后，原会话在新的请求中按普通用户授权。覆盖业务管理、Actuator、个人身份与图片所有权。 [鉴权集成测试](../../src/test/java/com/cityseek/integration/AuthorizationIntegrationTest.java)
- 图片删除事务回滚后文件保留；提交后物理清理失败时读取返回 404，后台重试可清除文件，其他到期记录仍可处理。旧图片没有上传元数据时仍可读取。 [图片集成测试](../../src/test/java/com/cityseek/integration/UploadOwnershipIntegrationTest.java)
- 在 501 名作者、20 万条交错关系上用 MySQL 8.4.13 的实际执行计划比较两种结构后采用 V11 索引，保留热门作者沿主键读取的计划。 [数据分布、原始计划与复现 SQL](2026-12-03-follower-page-index.md)

## 已有库升级

从上轮 V10 源码包的初始化 SQL 建立 MySQL 8.4.13 临时库，插入三条关注关系和临时、已绑定、已删除三种上传记录各一条，执行 V11 和 V12。原关系、路径及状态保留，只有已删除记录得到待清理时间。升级库和从本版脚本新建的数据库共 15 张表；逐表比对 `SHOW CREATE TABLE`，忽略自增计数值后定义一致。 [V11](../../src/main/resources/db/migration/V11__index_follow_author_id.sql) · [V12](../../src/main/resources/db/migration/V12__retry_deleted_uploads.sql)

## 当前版本 HTTP 单轮复测

Windows 客户端直连 Spring Boot 随机端口，使用 MySQL 8.0.36 和 Redis 7.2 容器。500 个请求、100 并发、4 个消费者、200 张券，受理 200 笔，业务拒绝 300 笔，传输错误 0。200 笔订单全部落库且成功状态可查，MySQL、Redis 均剩 0 张，结束时待确认消息与消费滞后均为 0。

| 观测对象 | P95 |
| --- | ---: |
| 全部 HTTP 下单响应 | 2574.20 ms |
| 受理订单从发起请求至 MySQL 首次可见 | 4687.72 ms |
| 受理订单从发起请求至 Redis 成功状态首次可见 | 4689.34 ms |

可见时间包括后台轮询等待与查询用时。本次只测上述一种配置。2026-11-25 的消费者数量对照属于提交 `58923ec`，当时受理路径尚未增加同步 MySQL 凭据。 [本轮同参数命令](2026-12-03-workspace-verification.md#当前版本单轮压测) · [历史对照](2026-11-25-compose-benchmark.md#秒杀与订单一致性)

## 独立复审中的两项业务观察

在另一套隔离 Compose 中，用真实登录用户和已存在的笔记 4 构造一个收件箱，通过 Nginx 请求后端，并执行实际页面脚本的标签切换与触底处理函数。三次请求返回 `[4]`、`[]`、`[4]`，页面列表最终包含两个 4。测试驱动了滚动处理函数；后端和页面脚本均来自交付版本。空页保留最后时间但重置偏移量，页面也没有记录已到底。 [空页游标](../../src/main/java/com/cityseek/service/impl/BlogServiceImpl.java) · [页面追加和滚动处理](../../web/info.html)

同一临时库中，普通用户对无对应用户记录的作者 ID 发起关注后，查询“是否关注”返回 true。关系表的写入校验了重复和自关注，未检查目标用户存在性。 [关注写入](../../src/main/java/com/cityseek/service/impl/FollowServiceImpl.java) · [关系表及用户联查](../../src/main/java/com/cityseek/mapper/FollowMapper.java)

另有一项静态核对发现：活动未发布就绪时，接口返回 `not_ready` 拒绝，但 `VoucherOrderMetrics` 的固定标签列表缺少这个原因。该分支的拒绝次数会在指标中漏记，业务返回和库存不受影响。 [下单分支](../../src/main/java/com/cityseek/service/impl/VoucherOrderServiceImpl.java) · [指标定义](../../src/main/java/com/cityseek/metrics/VoucherOrderMetrics.java)
