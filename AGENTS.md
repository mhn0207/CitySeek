# CitySeek 项目约定

- CitySeek 是本地生活服务项目，包含商铺检索、探店和优惠券秒杀。后端使用 Java 17、Spring Boot、MySQL 和 Redis。项目入口见 `README.md`，网页开发说明见 `web/README.md`。
- `web/` 是由 Nginx 提供的 Vue 2 静态页面，无需 npm 打包。修改网页后，在仓库根目录运行 `node --test "src/test/web/*.test.*"`。
- 修改后端后，在仓库根目录运行 `mvn test`。部分集成测试通过 Docker 启动 MySQL 和 Redis。检查测试报告中的 `Skipped` 数量，交付时说明哪些检查实际运行、哪些被跳过。
- 秒杀接口受理请求后会异步生成订单。修改库存扣减、重试或补偿时，分别验证请求受理和订单最终状态，核对数据库订单数与剩余库存，覆盖重复下单及失败恢复。定向验证可在仓库根目录运行 `mvn -Dtest=VoucherOrderReliabilityIntegrationTest test`。
- `src/main/resources/db/cityseek.sql` 含删表语句，只用于初始化新建空库。更新已有数据库前，先核对目标库及需要保留的数据，再从 `src/main/resources/db/migration/` 按版本顺序执行尚未应用的迁移。
- 启动项目按 `README.md` 的「快速启动」操作。秒杀压测先读 `docs/SECKILL_LOAD_TEST.md`，确认本次测哪些指标。报告中标明本次实测结果，引用以往数据时注明它来自哪份历史记录。
