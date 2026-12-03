# CitySeek Seckill Load Test Result

- Executed at: 2026-12-03T17:29:08.7183662
- Runtime: Spring Boot random HTTP port + Testcontainers MySQL 8.0.36 + Redis 7.2
- Result: **PASS**

| Metric | Value |
| --- | ---: |
| Requests | 500 |
| Concurrency | 100 |
| Order consumers | 4 |
| Pending minimum idle | 30s |
| Pending recovery interval | 5s |
| Initial stock | 200 |
| Connect timeout (ms) | 5000 |
| Request timeout (ms) | 10000 |
| Wall time (s) | 4.06 |
| Throughput (requests/s) | 123.13 |
| Average latency (ms) | 741.83 |
| P50 latency (ms) | 291.96 |
| P95 latency (ms) | 2659.34 |
| P99 latency (ms) | 2660.65 |
| Business success rate (%) | 40.00 |
| Transport success rate (%) | 100.00 |
| Accepted | 200 |
| Rejected | 300 |
| Transport errors | 0 |
| MySQL orders | 200 |
| MySQL remaining stock | 0 |
| Redis remaining stock | 0 |
| SUCCESS status records | 200 |

Consistency passes only when accepted requests, persisted orders, status records, and both stock values agree exactly.

## Phase measurements and diagnostics

Completion is first observed by a background poller (100 ms sleep between polls). Latencies start immediately before each HTTP send; they exclude client executor queueing. Database/SUCCESS observations are upper bounds, include query time, and add measurement load.

| Metric | Value |
| --- | ---: |
| Database drain within configured timeout (ms: 30000) | true |
| SUCCESS drain within subsequent timeout (ms: 15000) | true |
| Observed database completions | 200 |
| Observed SUCCESS completions | 200 |
| Post-HTTP SUCCESS drain (ms) | 5626.61 |
| Request to DB visibility P50 (ms) | 4786.2873 |
| Request to DB visibility P95 (ms) | 6749.9843 |
| Request to DB visibility P99 (ms) | 7281.5163 |
| Request to SUCCESS visibility P50 (ms) | 4788.9785 |
| Request to SUCCESS visibility P95 (ms) | 6751.4442 |
| Request to SUCCESS visibility P99 (ms) | 7282.8655 |
| Observer error | none |
| Consumer processing samples | 200 |
| Consumer processing mean (ms) | 145.806139 |
| Consumer processing max (ms) | 559.1438 |
| cityseek.order.retry | 0.0 |
| cityseek.order.compensated | 0.0 |
| cityseek.order.dlq | 0.0 |
| Final Pending | 0 |
| Final consumer lag | 0 |

Completion percentiles describe observed orders only; check counts and drain flags before interpreting them. Consumer processing includes lock, DB transaction, status update and ACK, but excludes queue wait. Final Pending and lag are end snapshots, not peak backlog measurements.

Request error categories: {}
