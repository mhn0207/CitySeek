# 多作者关注表的 Feed 分页索引

2026-12-03 在隔离的 Docker MySQL 8.4.13 上，对照了 Feed 投递实际使用的查询。每页取某作者最多 200 条关注关系，按主键升序，下一页从上一页的末条 ID 继续。查询读取关系的四个字段，与 `FeedEventDispatcher` 的 MyBatis 查询一致。

确定性生成的 200,000 条关系来自 50,000 名关注者和 501 名作者。每名关注者关注 4 名不同作者。热门作者有 40,000 名粉丝，取样的普通作者有 320 名，稀疏作者有 16 名。各作者的关系在主键顺序上交错。原表保留主键和 `UNIQUE(user_id, follow_user_id)`。在同一张表上增加候选索引 `(follow_user_id, id)`，两次分别执行 `ANALYZE TABLE` 再读取 `EXPLAIN ANALYZE`。查询没有指定索引提示。

| 作者与请求 | 起始游标 | 返回行 | 原结构扫描节点行数 | 增加候选索引后的扫描节点行数 | 优化器最终选择 |
| --- | ---: | ---: | ---: | ---: | --- |
| 热门，第一页 | 0 | 200 | 1,000 | 1,000 | 主键 |
| 热门，第二页 | 1,000 | 200 | 1,000 | 1,000 | 主键 |
| 普通，第一页 | 0 | 200 | 124,251 | 200 | 候选索引 |
| 普通，第二页 | 124,251 | 120 | 75,749 | 120 | 候选索引 |
| 稀疏，第一页 | 0 | 16 | 200,000 | 16 | 候选索引 |
| 稀疏，最后一条之后 | 189,487 | 0 | 10,513 | 0 | 候选索引 |

表中数字来自最下层 `Index range scan` 的 `actual rows`，每次迭代一次。它是该执行计划节点向上层返回的行数，不代表物理磁盘读次数。稀疏作者末条之后的查询单独检查空页代价；正常投递遇到不足 200 条的页面就会结束。普通作者的两页均对应真实的投递路径。

**决定采用 V11 索引。** 普通与稀疏作者的分页可以直接定位到自己的关系，热门作者仍可沿主键取够一页。保留原唯一索引来约束重复关注。代价是每次关注或取关要多维护一棵索引；本次对照没有测量写入吞吐，也没有据此推断整个 Feed 的投递延迟。

随后在同一隔离环境重建旧结构的 `tb_follow`，复制上述 200,000 条关系并运行仓库的 [V11 迁移](../../src/main/resources/db/migration/V11__index_follow_author_id.sql)。迁移后仍有 200,000 行，按 `information_schema.statistics.seq_in_index` 核对，原唯一索引和新索引的字段顺序均与初始化脚本一致。

## 复现

在空的 MySQL 8 临时库中用 mysql 客户端执行 [测量 SQL](follower-page-index-probe.sql)。脚本创建独立的测试表和存储过程。对照完成后可释放临时环境。 [本轮原始执行计划](2026-12-03-follower-page-plans.txt)

以下 PowerShell 命令在项目根目录运行。

```powershell
$probe = "cityseek-follow-probe-$([guid]::NewGuid().ToString('N').Substring(0,8))"
docker run --rm -d --name $probe --network none --tmpfs /var/lib/mysql:rw -e MYSQL_ALLOW_EMPTY_PASSWORD=yes -e MYSQL_DATABASE=index_probe mysql:8.4
try {
    $deadline = (Get-Date).AddMinutes(2)
    do {
        docker exec $probe mysql --protocol=tcp -h127.0.0.1 index_probe -e 'SELECT 1' 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { break }
        if ((Get-Date) -gt $deadline) { throw 'MySQL did not become ready' }
        Start-Sleep -Seconds 1
    } while ($true)
    Get-Content -Raw docs/performance/follower-page-index-probe.sql | docker exec -i $probe mysql --batch --raw index_probe
    if ($LASTEXITCODE -ne 0) { throw 'Query-plan probe failed' }
} finally {
    docker stop $probe
}
```
