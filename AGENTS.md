# CitySeek 项目约定

CitySeek 是本地生活服务项目，包含商铺检索、探店和优惠券秒杀。后端使用 Java 17、Spring Boot、MySQL 和 Redis。网页在 `web/`，是由 Nginx 提供的 Vue 2 静态页面，无需 npm 打包。

## 启动与通用验证

- 需要启动项目或做全栈联调时，在仓库根目录按 [README 的快速启动](README.md#快速启动) 操作。沿用已有的 `.env`，仅在缺少时从 `.env.example` 创建。单项验证直接运行下方对应命令。网页和 Nginx 的配置入口见 [网页开发说明](web/README.md)。
- 修改后端，在仓库根目录运行 `mvn test`。部分集成测试要用 Docker 启动 MySQL 和 Redis。检查测试报告里的 `Skipped`，交付时说明相关用例哪些实际运行、哪些被跳过。
- 修改网页，在仓库根目录运行 `node --test "src/test/web/*.test.*"`。

## 按改动验证关键行为

- **秒杀后端。** 请求受理后会异步生成订单。修改库存扣减、重试或补偿时，分别验证请求受理和订单最终状态，核对数据库订单数与剩余库存，覆盖重复下单及失败恢复。在仓库根目录可运行 `mvn -Dtest=VoucherOrderReliabilityIntegrationTest test`。
- **秒杀页面。** 对照 [商铺详情页](web/shop-detail.html) 和 [订单恢复测试](src/test/web/shop-order-recovery.test.cjs)。已受理或待确认时提示订单仍在处理，确认成功后显示成功，确认失败时显示已知原因。查询中断时，提示用户继续查询同一订单。
- **附近商铺。** 修改排序、分页或位置索引时，后端检查同距离商铺的顺序是否稳定、位置索引缺失时能否正常查询，见 [位置查询集成测试](src/test/java/com/cityseek/integration/ShopGeoIntegrationTest.java)。前端检查切换排序会回到第一页，以及旧请求的结果不会覆盖新列表，见 [商铺列表测试](src/test/web/shop-list.test.js)。
- **秒杀压测。** 根据本次目标和[压测记录和口径](docs/SECKILL_LOAD_TEST.md)选取指标。报告中说明统计口径和本次实测结果，引用以往数据时注明来源。只有目标不清且会改变结论时才询问。

## 数据库操作

- [初始化脚本](src/main/resources/db/cityseek.sql) 含删表语句，只用于初始化新建空库。
- 更新已有数据库前，先核对目标库和需要保留的数据，再从 [迁移脚本目录](src/main/resources/db/migration/) 按版本顺序执行尚未应用的迁移。
