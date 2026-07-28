# 报名、Redis Lua 竞拍与模拟支付验收清单

## 1. 验收边界

本清单覆盖：创建竞品预热、报名与 10% 保证金冻结、Redis Lua 出价裁决、Redis Stream 异步落库、成交结算、15 分钟支付截止、3 分钟保护期、超时罚没和迟到成功退款。

权威边界：

- Redis 是竞拍进行期价格、最高出价人、结束时间和版本的实时权威；不可用时拒绝出价，不回退 MySQL。
- MySQL 是报名、余额/冻结余额、资金流水、订单和支付流水的持久权威。
- Lua 接受出价后立即响应；MySQL 落库失败不撤销已接受结果，由 Stream pending 重试与恢复任务处理。

## 2. 部署前检查

### 2.1 数据库

先备份数据库，再按场景执行：

1. 全新数据库：`docs/init.sql`。
2. 全新数据库附加本功能：`docs/auction-registration-payment-schema.sql`。
3. 已运行 `redis-lua` 基线的数据库：`docs/auction-registration-payment-migration.sql`（MySQL 8+，可重复）。
4. 更老的数据库只有在确认缺少原竞拍加固字段时，才先执行一次 `docs/production-hardening-migration.sql`；该脚本不是可重复脚本。

执行后检查：

- `auction_items.deposit_rate=0.1000`、`redis_version`。
- `bids.(item_id, request_id)` 复合唯一且 `request_id` 非空、`redis_version`。
- `users.frozen_balance`。
- `orders.deposit_amount`、`payable_amount`、`pay_deadline`、`protect_until`、`version`，且 `item_id` 唯一。
- `auction_registrations`、`fund_flows`、`payment_records` 表及唯一键。

### 2.2 Redis

生产必须开启 AOF：

```text
appendonly yes
appendfsync everysec
```

`docs/deploy/docker-compose.yml` 已配置 AOF 与 `redis-data` 持久卷。检查：

```bash
redis-cli CONFIG GET appendonly
redis-cli CONFIG GET appendfsync
redis-cli INFO persistence
```

核心 key：

```text
auction:{auction}:{itemId}:state
auction:{auction}:{itemId}:registrants
auction:{auction}:{itemId}:ranking
auction:{auction}:{itemId}:requests
auction:{auction}:end:zset
auction:{auction}:bid:stream
auction:{auction}:bid:dlq
order:pay:timeout:zset
order:pay:confirm:zset
```

所有竞拍 Lua key 共享 `{auction}` hash tag，以满足 Redis Cluster 单槽脚本约束。

### 2.3 配置

以无凭据模板 `server/dy-api/src/main/resources/application-example.yml` 为准：

- `auction.bid.redis-lua-enabled=true`。
- Stream 默认组 `auction-bid-persistence`。
- `pending-idle-ms=30000`，`max-deliveries=5`。
- 支付截止 15 分钟，保护期 3 分钟。
- 演示环境可临时启用 `auction.payment.simulation-control-enabled=true`；生产必须为 `false`。

## 3. API 合同

### 3.1 报名

```http
POST /api/auction/{itemId}/register
Authorization: Bearer <buyer-jwt>
```

预期：仅待开始阶段可报名；首次报名冻结 `起拍价 × 10%`（`HALF_UP` 两位小数）；重复请求返回同一报名，不重复冻结。

```http
GET /api/auction/{itemId}/registration
GET /api/user/registrations
Authorization: Bearer <buyer-jwt>
```

单品未报名时，第一个接口返回 HTTP 200 且 `data=null`。

### 3.2 出价

```http
POST /api/auction/{itemId}/bid
Authorization: Bearer <buyer-jwt>
Content-Type: application/json

{
  "amount": 850.00,
  "requestId": "bid-user9-item7-0001"
}
```

客户端重试同一次操作必须复用 `requestId`。预期：未报名拒绝；合法出价由 Lua 原子接受并立即响应；同一 `requestId` 返回原裁决且 Stream 只新增一条；结束后拒绝新出价。

WebSocket 出价也必须携带相同的 `amount` 与 `requestId` 字段，并走同一个服务入口。

### 3.3 模拟支付

```http
POST /api/order/{orderId}/pay
Authorization: Bearer <buyer-jwt>
Content-Type: application/json

{ "mode": "SUCCESS" }
```

- 请求体或 `mode` 缺省：默认 `SUCCESS`。
- `PROCESSING` / `FAILED`：仅模拟控制开启时允许。
- 状态刷新：`GET /api/order/{orderId}/payment-status`。
- 演示结果控制：`POST /api/order/{orderId}/payment-simulation-result?result=SUCCESS`，仅模拟控制开启且订单属于当前买家时允许。

订单状态：

```text
WAIT_PAY -> PAYING -> PAID
WAIT_PAY/PAYING -> PAY_CONFIRMING -> PAID 或 CLOSED
CLOSED + 迟到成功 -> REFUNDING -> REFUNDED
```

成交后支付截止为 15 分钟。截止前已发起且仍处理中的支付进入最多 3 分钟保护期；保护期结束仍不成功则关闭订单并罚没保证金。支付成功与超时关闭通过 `status + version` CAS 竞争，只有赢家处理保证金；迟到成功只写成对支付/退款流水，不恢复已罚没保证金，也不增加内部余额。

## 4. 手工验收序列

1. 商家创建待开始竞品；检查 Redis `state` 已预热，MySQL 状态为 `PENDING`。
2. 买家 A、B 各报名一次；核对可用余额减少、冻结余额增加、报名记录为 `FROZEN`、`DEPOSIT_FREEZE` 流水唯一。
3. A 重复报名；确认余额、冻结余额和流水不再变化。
4. 商家开始竞拍；确认报名关闭，Redis registrants 包含 A、B。零报名竞品仍可开始，但管理端必须显示警告并二次确认。
5. 未报名 C 通过 HTTP 和 WebSocket 出价；均应拒绝。
6. A 使用唯一 `requestId` 合法出价；立即收到接受结果。使用相同 `requestId` 和不同金额重试；应返回第一次结果且 Stream 仅一条。
7. B 更高价出价；检查价格、最高出价人、排行、`bidCount`、`version` 单调增加。
8. 等待 Stream 消费；MySQL 每个 `requestId` 只有一条 bid，竞品快照版本不倒退。
9. 让竞拍结束；未中标者保证金释放，赢家保证金保留，订单 `payable_amount = final_price - deposit_amount`。
10. 路径一：默认模拟成功；订单变 `PAID`，尾款扣减、冻结保证金清零、报名变 `OFFSET`，资金动作只执行一次。
11. 路径二：`PROCESSING` 直到 15 分钟；订单进入 `PAY_CONFIRMING`，3 分钟保护期内改为 `SUCCESS` 应支付成功。
12. 路径三：保护期结束仍 `PROCESSING/FAILED`；订单变 `CLOSED`，保证金 `FORFEITED`。
13. 在已关闭订单上模拟迟到 `SUCCESS`；订单变 `REFUNDED`，出现等额 `PAYMENT`/`REFUND` 流水，保证金仍为 `FORFEITED`。
14. 并发触发支付成功和保护期关闭；最终只能是 `PAID` 或 `CLOSED`，`DEPOSIT_OFFSET` 与 `DEPOSIT_FORFEIT` 只能出现一个。
15. 商家取消待开始/进行中竞拍；所有应退保证金释放，Redis 终态不能被 after-commit 预热重新激活。

## 5. Stream、Pending 与 DLQ

```bash
redis-cli XINFO GROUPS 'auction:{auction}:bid:stream'
redis-cli XPENDING 'auction:{auction}:bid:stream' auction-bid-persistence
redis-cli XINFO CONSUMERS 'auction:{auction}:bid:stream' auction-bid-persistence
redis-cli XRANGE 'auction:{auction}:bid:dlq' - +
```

- 成功持久化后才 ACK。
- 失败消息留在 pending，空闲 30 秒后可被其他消费者认领。
- 第 5 次失败原子写入 DLQ 并 ACK 原消息；DLQ 保留原事件和真实失败原因。
- 启动恢复日志应报告恢复竞品/报名数、失败项、pending 和 DLQ 数量。

## 6. 自动化验证命令

```powershell
$env:MAVEN_OPTS='-Xms128m -Xmx768m -XX:MaxMetaspaceSize=256m -XX:ReservedCodeCacheSize=128m'
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false '-Dtest=PaymentRaceIT' test
mvn -f server/pom.xml test
mvn -f server/pom.xml package
npm --prefix frontend-user test
npm --prefix frontend-user run lint
npm --prefix frontend-user run build
npm --prefix frontend-admin test
npm --prefix frontend-admin run lint
npm --prefix frontend-admin run build
```

真实 Redis Lua 测试是 opt-in，必须指向可清理的隔离逻辑数据库：

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false `
  '-Dtest=RedisBidAdjudicatorIT' `
  '-Dredis.it=true' '-Dredis.it.isolated=true' `
  '-Dredis.it.host=127.0.0.1' '-Dredis.it.port=6379' `
  '-Dredis.it.database=15' test
```

如需密码再加 `-Dredis.it.password=...`。该测试会删除隔离 DB 中共享的竞拍 Stream/ZSet key；严禁指向开发、测试共享或生产 Redis DB。

`PaymentRaceIT` 是可执行的服务级并发合同：真实运行 `PaymentServiceImpl` 和 `DepositSettlementServiceImpl`，以线程安全内存替身模拟 MySQL 的订单、报名、余额和唯一流水约束。它直接断言只产生一条 `DEPOSIT_OFFSET` 或 `DEPOSIT_FORFEIT` 终态流水，但不等价于真实 Spring 事务/MySQL 隔离级别集成测试。

## 7. 2026-07-28 环境限制

- 当前机器未安装 Docker、`redis-server` 或 `redis-cli`，且未提供外部隔离 Redis，因此 `RedisBidAdjudicatorIT` 只完成编译并在默认模式下跳过；没有宣称真实 Lua 已运行。
- 机器有 MySQL 客户端，但没有获批的隔离测试库；未连接、未读取真实 `application.yml` 凭据，也未对用户业务库执行写测试。真实 MySQL 事务/行锁/迁移仍需在隔离库验收。
- 当前 Codex 运行环境没有可用浏览器，因此没有宣称交互式或截图视觉验收；前端自动化测试、lint、TypeScript/Vite build 是可执行门禁。
- 管理端的冻结保证金合计是 `registrationCount × depositAmount` 的明确“估算值”；后端目前没有持久化的 `frozenDepositTotal` 聚合字段。
