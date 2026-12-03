# CitySeek 项目约定

- CitySeek 是本地生活服务项目，包含商铺检索、探店和优惠券秒杀。后端使用 Java 17、Spring Boot、MySQL 和 Redis。项目入口见 `README.md`，网页开发说明见 `web/README.md`。
- `web/` 是由 Nginx 提供的 Vue 2 静态页面，无需 npm 打包。修改网页后，在仓库根目录运行 `node --test "src/test/web/*.test.*"`。
- 修改后端后，在仓库根目录运行 `mvn test`。部分集成测试通过 Docker 启动 MySQL 和 Redis。检查测试报告中的 `Skipped` 数量，交付时说明哪些检查实际运行、哪些被跳过。
- 秒杀接口受理请求后会异步生成订单。修改库存扣减、重试或补偿时，分别验证请求受理和订单最终状态，核对数据库订单数与剩余库存，覆盖重复下单及失败恢复。定向验证可在仓库根目录运行 `mvn -Dtest=VoucherOrderReliabilityIntegrationTest test`。
- `src/main/resources/db/cityseek.sql` 含删表语句，只用于初始化新建空库。更新已有数据库前，先核对目标库及需要保留的数据，再从 `src/main/resources/db/migration/` 按版本顺序执行尚未应用的迁移。
- 需要启动项目或做全栈联调时，按 `README.md` 的「快速启动」操作。沿用已有的 `.env`，仅在缺少时从 `.env.example` 创建。单项验证直接运行对应命令。
- 秒杀压测根据本次目标和 `docs/SECKILL_LOAD_TEST.md` 选取指标。报告中说明统计口径和本次实测结果，引用以往数据时注明它来自哪份历史记录。只有目标不清且会改变结论时才询问。
