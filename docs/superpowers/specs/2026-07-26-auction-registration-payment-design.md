# 竞拍报名、Redis Lua 裁决、异步落库与模拟支付设计

## 1. 背景

当前 `codex/redis-lua-bid-adjudication` 分支已经具备 Redis Lua 出价裁决、Redis Stream 写入、竞拍排行榜和基础订单支付能力，但仍存在以下问题：

- 用户无需报名即可出价。
- 每次出价都会冻结全部报价，被超越后再解冻，不符合固定保证金规则。
- Lua 裁决成功后仍在请求线程同步写 MySQL，Stream 没有消费、重试和死信机制。
- 创建竞品时没有预热完整的 Redis 实时状态。
- 支付只有一次本地余额扣减，缺少支付流水、截止时间、保护期、幂等与补偿。
- 用户端和管理端没有完整展示报名、保证金、支付中间态和截止倒计时。

本设计在该分支基础上增加一条完整业务链：

```text
创建竞品并预热
  -> 用户报名并冻结保证金
  -> 开始竞拍并关闭报名
  -> Redis Lua 原子裁决
  -> 立即响应并通过 Redis Stream 异步落库
  -> 成交生成订单
  -> 模拟支付、保护期确认或超时关闭
  -> 保证金抵扣、释放或罚没
```

支付临界状态处理遵循现有文档：

- `docs/payment-deposit-timeout-design.md`
- `docs/business-flow-master.md`

## 2. 目标与非目标

### 2.1 目标

- 报名窗口从竞品创建后开放，到商家开始竞拍时关闭。
- 报名时一次性冻结起拍价的 10% 作为保证金。
- 未报名用户不能出价。
- Redis 是竞拍进行期间价格、最高出价者、结束时间和版本的实时权威。
- Lua 原子完成出价校验、状态更新和 Stream 事件写入，成功后立即响应。
- Stream 消费者幂等写入出价记录和竞品快照。
- 订单、支付、余额、保证金和资金流水以 MySQL 为权威。
- 模拟支付覆盖立即成功、处理中、失败、保护期确认和迟到成功退款。
- 优化用户端报名/竞拍/支付页面及管理端开拍确认体验。

### 2.2 非目标

- 不接入微信、支付宝或银行卡真实渠道。
- 不引入新的独立消息中间件。
- 不实现多级保证金比例、优惠券、分期或复杂退款审核。
- 不重构与本业务链无关的认证、直播或通知模块。

## 3. 已确认的业务规则

### 3.1 报名

- 竞品创建成功后立即开放报名。
- 商家开始竞拍时原子关闭报名。
- 重复报名幂等返回原报名记录，不重复冻结。
- 无人报名时允许开始竞拍，但管理端必须明确警告并二次确认。
- 首次报名后锁定起拍价、加价幅度、封顶价、竞拍时长、延时秒数和保证金比例；商家仍可修改名称、描述和图片。

### 3.2 保证金

- 保证金金额为 `起拍价 × 10%`，按货币规则保留两位小数。
- 起拍价不得低于 0.10 元，保证金使用 `HALF_UP` 保留两位小数，确保有效竞品不会得到零保证金。
- 加价幅度必须大于 0；封顶价存在时必须不低于“起拍价 + 加价幅度”，确保竞拍至少存在一个合法报价。
- 报名时从可用余额扣减并计入冻结余额。
- 后续出价不追加冻结资金。
- 未中标用户在竞拍结束后解冻保证金。
- 中标用户的保证金保持冻结并抵扣成交尾款。
- 支付成功后保证金状态变为 `OFFSET`。
- 买家超时未支付时保证金状态变为 `FORFEITED`。
- 商家取消或系统异常时保证金全额释放。

### 3.3 支付时间

- 成交后支付期限为 15 分钟。
- 截止前已经发起且仍在处理的支付进入最长 3 分钟保护期。
- 未发起支付的订单到期后直接关闭并罚没保证金。
- 保护期结束仍未成功的支付经渠道查询确认后关闭订单并罚没保证金。
- 关闭后收到迟到成功结果时进入退款流程，不直接恢复订单。

## 4. 总体架构

采用混合权威模型。

### 4.1 MySQL 职责

MySQL 是以下数据的最终权威：

- 用户可用余额和冻结余额。
- 竞拍报名记录。
- 保证金状态。
- 资金流水。
- 出价历史记录。
- 竞品持久化快照。
- 订单和支付流水。

报名、支付、订单状态转换和资金处理必须在数据库事务内完成。

### 4.2 Redis 职责

Redis 是竞拍进行期间以下状态的实时权威：

- 当前价格和最高出价者。
- 有效出价次数和实时版本。
- 实际结束时间和延时结果。
- 已报名用户集合。
- 排行榜。
- 客户端出价请求幂等结果。
- 竞拍结束调度。
- 出价持久化事件。
- 支付截止和确认调度。

竞拍期间 Redis 不可用时拒绝出价，不降级到 MySQL 裁决，避免两个裁决中心。

### 4.3 数据流

```text
创建或报名请求
  -> MySQL 事务提交
  -> after-commit 同步 Redis

出价请求
  -> Redis Lua 原子裁决
  -> 更新实时状态、排行榜和请求幂等结果
  -> XADD BID_ACCEPTED
  -> 立即响应并广播 WebSocket

Redis Stream
  -> Consumer Group
  -> MySQL 幂等事务落库
  -> ACK
  -> 失败保留 Pending、定时认领、重试或进入 DLQ
```

## 5. 数据模型

### 5.1 `auction_items`

新增或明确以下字段：

- `deposit_rate DECIMAL(5,4) NOT NULL DEFAULT 0.1000`
- `redis_version BIGINT NOT NULL DEFAULT 0`

竞品状态继续使用：

- `1 PENDING`
- `2 ACTIVE`
- `3 ENDED`
- `4 SOLD`
- `5 CANCELLED`

`PENDING` 同时表示报名开放；进入 `ACTIVE` 后报名关闭。

### 5.2 `auction_registrations`

保存用户对单个竞品的报名和保证金状态：

```text
id
registration_no
item_id
user_id
deposit_rate
deposit_amount
status
registered_at
released_at
offset_at
forfeited_at
created_at
updated_at
```

状态：

- `FROZEN`
- `RELEASED`
- `OFFSET`
- `FORFEITED`
- `REFUNDING`
- `REFUNDED`

约束：

- `UNIQUE (registration_no)`
- `UNIQUE (item_id, user_id)`
- `INDEX (user_id, status)`
- `INDEX (item_id, status)`

### 5.3 `fund_flows`

保存所有保证金资金动作：

```text
flow_no
biz_no
registration_id
order_id
item_id
user_id
amount
type
status
created_at
updated_at
```

资金类型：

- `DEPOSIT_FREEZE`
- `DEPOSIT_RELEASE`
- `DEPOSIT_OFFSET`
- `DEPOSIT_FORFEIT`
- `REFUND`

每个资金动作使用稳定业务号，例如：

```text
DEPOSIT_FREEZE:{itemId}:{userId}
DEPOSIT_RELEASE:{itemId}:{userId}
DEPOSIT_OFFSET:{orderId}
DEPOSIT_FORFEIT:{orderId}
REFUND:{payNo}
```

`UNIQUE (biz_no, type)` 防止重复任务重复处理资金。

### 5.4 `bids`

新增：

- `request_id VARCHAR(64) NOT NULL`
- `redis_version BIGINT NOT NULL`

约束：

- `UNIQUE (item_id, request_id)`
- `INDEX (item_id, redis_version)`

Stream 重复投递时命中唯一键并视为已经处理。

### 5.5 `orders`

新增或调整：

```text
deposit_amount
payable_amount
pay_deadline
protect_until
status
version
paid_at
closed_at
```

订单状态：

- `WAIT_PAY`
- `PAYING`
- `PAY_CONFIRMING`
- `PAID`
- `CLOSE_PENDING`
- `CLOSED`
- `REFUNDING`
- `REFUNDED`

金额关系：

```text
payable_amount = final_price - deposit_amount
```

### 5.6 `payment_records`

每笔模拟支付单独保存：

```text
pay_no
order_id
user_id
amount
channel
channel_trade_no
status
requested_at
paid_at
closed_at
raw_notify
created_at
updated_at
```

支付状态：

- `INIT`
- `PROCESSING`
- `SUCCESS`
- `FAILED`
- `CLOSED`
- `SUCCESS_LATE`
- `REFUNDING`
- `REFUNDED`

同一订单重复点击支付时返回已有未完成支付单。

## 6. Redis 数据模型

### 6.1 竞拍状态

```text
auction:{itemId}:state
```

Hash 字段：

```text
itemId
status
startPriceCents
currentPriceCents
currentBidderId
bidCount
incrementCents
maxPriceCents
actualEndTimeMs
delaySeconds
version
```

### 6.2 报名集合

```text
auction:{itemId}:registrants
```

Set 成员为用户 ID。Lua 必须先执行 `SISMEMBER`，未报名则返回 `NOT_REGISTERED`。

### 6.3 请求幂等

```text
auction:{itemId}:requests
```

客户端生成 `requestId`。Lua 先检查请求是否已经成功处理；重复请求返回首次裁决结果，不重复增加价格、计数或 Stream 消息。整个 Key 的过期时间覆盖竞拍周期并额外保留 24 小时。

### 6.4 排行榜与结束调度

```text
auction:{itemId}:ranking
auction:end:zset
```

排行榜按用户最高有效出价排序。结束 ZSet 使用实际结束时间毫秒数作为 score。

### 6.5 Stream

```text
auction:bid:stream
auction:bid:dlq
```

事件字段：

```text
event
requestId
itemId
userId
amountCents
oldPriceCents
oldBidderId
bidCount
actualEndTimeMs
delayed
sold
version
acceptedAtMs
```

消费组名称固定并支持多实例竞争消费。

### 6.6 支付调度

```text
order:pay:timeout:zset
order:pay:confirm:zset
```

订单创建后加入超时 ZSet；进入保护期后加入确认 ZSet。定时任务先 `ZREM` 抢占再处理，数据库扫描作为兜底。

## 7. 核心流程

### 7.1 创建竞品和预热

1. 校验直播间及商家权限。
2. 在 MySQL 创建 `PENDING` 竞品，保存保证金比例 10%。
3. 数据库事务提交后写 Redis 状态 Hash。
4. 初始化空的报名集合、排行榜和请求幂等 Key。
5. Redis 同步失败不回滚已提交的竞品；记录错误并由启动竞拍前的全量重建修复。

### 7.2 报名

报名和开始竞拍都锁定同一竞品记录，确保两个操作串行：

1. `SELECT ... FOR UPDATE` 读取竞品。
2. 校验竞品仍为 `PENDING`。
3. 计算 `start_price × 10%`。
4. 检查 `(item_id, user_id)` 是否已经报名。
5. 原子扣减可用余额、增加冻结余额。
6. 插入报名记录和冻结资金流水。
7. 提交后将用户加入 Redis 报名集合。
8. Redis 同步失败时报名仍以 MySQL 成功为准；开始竞拍前会重建完整集合。

### 7.3 开始竞拍

1. 锁定竞品记录。
2. 校验状态为 `PENDING`。
3. 统计报名人数；零报名不阻止开始。
4. 更新开始时间、计划结束时间、实际结束时间和 `ACTIVE` 状态。
5. 提交后从 MySQL 重新读取竞品及全部有效报名。
6. 原子替换 Redis 状态和报名集合，并加入结束 ZSet。
7. 广播 `STARTED`。

开始事务提交后，不再接受报名。

### 7.4 Lua 出价裁决

输入：

```text
itemId
userId
amountCents
nowMs
requestId
```

Lua 按顺序执行：

1. 检查 `requestId` 是否已经成功处理。
2. 检查竞品实时状态存在。
3. 检查用户位于报名 Set。
4. 检查竞品为 `ACTIVE`。
5. 检查尚未到期。
6. 检查用户不是当前最高出价者。
7. 检查金额不超过封顶价。
8. 检查金额不低于 `currentPrice + increment`。
9. 如命中延时窗口，更新实际结束时间和 ZSet。
10. 更新当前价格、最高出价者、次数和版本。
11. 更新排行榜。
12. 达到封顶价时将实时状态置为 `SOLD` 并移除结束任务。
13. 写入 `BID_ACCEPTED` Stream 事件。
14. 保存请求幂等结果。
15. 返回裁决结果。

Lua 成功后 API 立即响应并广播 WebSocket，不等待 MySQL。

### 7.5 Stream 异步落库

消费者读取 `BID_ACCEPTED`：

1. 按 `(item_id, request_id)` 检查该竞品事件是否已处理。
2. 插入出价历史。
3. 仅当事件版本高于竞品持久化版本时更新竞品快照。
4. 在同一数据库事务提交。
5. 成功后 ACK。

失败处理：

- 普通失败保留在 Pending List。
- 定时任务使用自动认领处理超时消息。
- 最多重试 5 次。
- 超过阈值后写入 `auction:bid:dlq`，再 ACK 原消息。
- 运维对账根据 Redis 最终版本修复 MySQL 快照。

已经成功响应的出价不会因 MySQL 暂时故障撤销。

### 7.6 竞拍结束

1. 结束任务读取 Redis 实时状态。
2. 使用 Redis 最终版本、价格和赢家同步 MySQL 竞品终态。
3. 没有赢家时进入 `ENDED` 并释放所有报名保证金。
4. 有赢家时进入 `SOLD`：
   - 批量释放所有未中标用户保证金。
   - 赢家保证金保持 `FROZEN`。
   - 幂等生成 `WAIT_PAY` 订单。
   - 设置 `pay_deadline = 成交时间 + 15 分钟`。
   - 设置 `protect_until = pay_deadline + 3 分钟`。
   - 设置应付尾款为成交价减保证金。
   - 加入支付超时 ZSet。
5. 广播成交结果和支付截止时间。

迟到 Stream 事件只能补充出价历史，不能用旧版本覆盖竞品终态。

### 7.7 正常模拟支付

1. 用户点击支付。
2. 校验订单属于当前用户且可支付。
3. 重复点击返回已有活动支付单。
4. 创建 `payment_record`。
5. 订单从 `WAIT_PAY` 进入 `PAYING`。
6. 调用模拟支付网关。
7. 默认模式立即返回成功。
8. 在同一事务内：
   - 订单通过状态和版本条件更新为 `PAID`。
   - 支付流水更新为 `SUCCESS`。
   - 赢家保证金从 `FROZEN` 更新为 `OFFSET`。
   - 冻结余额扣减保证金。
   - 可用余额扣减应付尾款。
   - 写入保证金抵扣和支付资金流水。
9. 从支付调度 ZSet 移除订单。

### 7.8 支付保护期和超时

到达支付截止时间时：

- `WAIT_PAY` 且没有处理中支付单：
  - 订单通过状态和版本条件进入 `CLOSED`。
  - 保证金进入 `FORFEITED`。
- `PAYING` 或存在处理中支付单：
  - 订单进入 `PAY_CONFIRMING`。
  - 加入确认 ZSet。
  - 主动查询模拟支付网关。

保护期结束时：

- 渠道成功：订单进入 `PAID`，保证金 `OFFSET`。
- 渠道明确失败或关闭：订单进入 `CLOSED`，保证金 `FORFEITED`。
- 渠道仍处理中：本演示系统按保护期结束规则关闭；后续成功按迟到支付处理。

### 7.9 支付成功与最终关闭并发

支付成功处理和保护期结束后的最终关闭可能同时执行。两者都使用当前订单状态和 `version` 作为更新条件。

只有影响一行的事务获得状态处理权，并在同一事务内处理支付流水、保证金和资金流水。更新零行的一方必须重新读取订单，不得继续执行资金动作。

- 支付事务先成功：订单 `PAID`，保证金 `OFFSET`，关闭任务跳过。
- 关闭事务先成功：订单 `CLOSED`，保证金 `FORFEITED`，迟到成功进入退款流程。

支付截止时，如果已经发起支付，不会直接参与最终关闭竞争，而是先进入 3 分钟保护期。

### 7.10 迟到支付

订单已经 `CLOSED` 后收到成功结果：

1. 支付流水标记 `SUCCESS_LATE`。
2. 订单进入 `REFUNDING`。
3. 模拟执行原路退款。
4. 支付流水和订单进入 `REFUNDED`。
5. 保证金保持超时规则的 `FORFEITED`；仅退还迟到支付的尾款。

## 8. API 设计

### 8.1 用户端

```text
POST /api/auction/{id}/register
GET  /api/auction/{id}/registration
GET  /api/user/registrations
POST /api/auction/{id}/bid
GET  /api/auction/{id}/ranking
GET  /api/user/orders
POST /api/order/{id}/pay
GET  /api/order/{id}/payment-status
POST /api/order/{id}/payment-simulation-result
```

出价请求使用 JSON：

```json
{
  "amount": 1310.00,
  "requestId": "client-generated-uuid"
}
```

兼容现有 HTTP 和 WebSocket 入口，但两者必须调用同一个 Lua 裁决服务。

模拟支付默认立即成功。仅开发配置允许指定：

- `SUCCESS`
- `PROCESSING`
- `FAILED`

开发配置开启时，订单买家可通过 `payment-simulation-result` 接口把既有模拟支付单切换为 `SUCCESS`、`PROCESSING` 或 `FAILED`，用于验证保护期成功、最终关闭和迟到成功退款；生产配置必须关闭该接口。

### 8.2 管理端

现有创建、编辑和开始竞拍接口保持兼容。返回模型新增：

- 保证金比例和金额。
- 报名人数。
- 冻结保证金总额。
- Redis 预热状态或失败提示。

开始竞拍接口内部负责关闭报名并重建 Redis。

## 9. 前端设计

### 9.1 用户端

延续现有深色直播风格，围绕单一主操作展示。

报名阶段：

- 明确展示 `报名中`、起拍价、10% 保证金金额和报名人数。
- 在按钮前说明未中标退回、中标抵扣和超时罚没。
- 报名成功后展示 `已报名 / 保证金冻结中`。
- 开始前禁用出价操作。

竞拍阶段：

- 集中展示实时价格、倒计时、最低出价和延时规则。
- 已报名用户显示保证金状态。
- 未报名用户显示报名已截止且不可出价。
- 出价时生成稳定 `requestId`，网络重试复用原请求号。
- WebSocket 更新价格和结束时间，接口查询作为断线兜底。

支付阶段：

- 展示支付倒计时。
- 展示成交价、保证金抵扣和应付尾款拆分。
- `PAYING` 时禁用重复支付。
- `PAY_CONFIRMING` 显示“正在确认最后一笔支付结果”，不显示失败。
- `CLOSED` 明确说明保证金已按规则罚没。
- `PAID` 展示支付成功和保证金已抵扣。

### 9.2 管理端

- 创建和编辑页面实时预览保证金金额。
- 首次报名后禁用竞拍规则字段，只允许编辑名称、描述和图片，避免已冻结保证金与竞拍规则不一致。
- 竞拍列表展示报名人数和冻结保证金总额。
- 开拍确认框说明开始后关闭报名并重建 Redis。
- 零报名竞品显示警告并二次确认，但允许开始。
- 订单列表展示支付截止、保护期状态和保证金结果。

## 10. 异常恢复

### 10.1 Redis 同步失败

- 创建或报名事务已经成功时不回滚 MySQL。
- 记录结构化错误。
- 开始竞拍前从 MySQL 全量重建 Redis。
- 应用启动时预热进行中的竞拍和报名集合。

### 10.2 Redis 裁决不可用

- 出价失败并提示稍后重试。
- 不切换到 MySQL 出价路径。
- Redis 使用 AOF 持久化。

### 10.3 MySQL 暂时不可用

- 报名、订单和支付请求失败并回滚资金事务。
- 已被 Redis 接受的出价继续保留，Stream 消费者稍后重试。

### 10.4 消费积压

- 暴露 Stream pending、重试和 DLQ 日志指标。
- 竞拍结束同步 Redis 最终快照，不依赖所有历史事件已经消费。
- 后续消费只允许高版本更新快照。

## 11. 测试设计

### 11.1 单元测试

- 保证金按起拍价 10% 计算并正确舍入。
- 报名、保证金、订单和支付状态转换。
- 尾款计算。
- 支付截止和保护期计算。
- 重复支付返回同一支付单。
- 资金业务号稳定且幂等。

### 11.2 Redis 集成测试

- 未报名出价返回 `NOT_REGISTERED`。
- 重复 `requestId` 只增加一次价格、次数和 Stream 消息。
- 并发出价只接受符合实时价格的一组结果。
- 最低步长、封顶价、当前赢家和截止边界。
- 延时同时更新状态 Hash 和结束 ZSet。
- Lua 状态更新与 `XADD` 保持原子。

### 11.3 数据库集成测试

- 重复报名不重复冻结。
- 报名和开始竞拍竞争。
- 余额不足报名失败。
- Stream 重复消费只插入一次。
- 低版本事件不能覆盖高版本快照。
- 竞拍结束释放未中标保证金并保留赢家保证金。
- 支付成功与超时关闭并发只有一个终态。
- 重复任务不重复抵扣、释放或罚没。
- 迟到成功进入退款流程。

### 11.4 前端验证

- 用户端和管理端 TypeScript 构建通过。
- ESLint 通过。
- 报名按钮、已报名状态、未报名禁投、实时倒计时和延时更新。
- 支付金额拆分、支付处理中、确认中、成功和关闭状态。
- 零报名开拍警告。

## 12. 验收标准

- 竞品创建后 Redis 中立即存在待开始状态。
- 用户只能在待开始阶段报名，且只冻结一次起拍价 10%。
- 未报名用户无法通过 HTTP 或 WebSocket 出价。
- Lua 成功后接口响应不等待 MySQL。
- 每个接受的出价最终在 MySQL 中恰好存在一条记录。
- 消费失败可重试，超过 5 次进入 DLQ。
- 竞拍结束后未中标保证金释放，赢家保证金进入订单抵扣链路。
- 默认模拟支付可成功完成尾款和保证金抵扣。
- 15 分钟截止与 3 分钟保护期按设计运行。
- 支付和超时竞争不会产生同时支付成功又罚没保证金的结果。
- 两个前端能够构建，并展示完整报名、竞拍和支付状态。

## 13. 实施边界

实施将在 `codex/redis-lua-bid-adjudication` 当前提交基础上创建新的 `codex/` 前缀分支。

已有工作区中的未提交文件属于用户，实施过程中：

- 仅在必要文件上做最小合并。
- 不覆盖或清理无关修改。
- 构建产物不纳入功能提交。
- 数据库变更以可重复执行的迁移 SQL 和独立的初始化附加 SQL 交付，不覆盖工作区中已有的 `docs/init.sql` 用户改动。

## 14. 实施状态（2026-07-28）

### 14.1 已实现

- 报名、固定 10% 保证金冻结、首次报名后的规则锁定及报名 API。
- 创建/开拍预热 Redis，未报名拦截、`requestId` 幂等、同槽 Lua 原子出价裁决和 Redis-only 写路径。
- Redis Stream 消费组落库、pending 认领、最多 5 次投递及原子 DLQ+ACK。
- Redis 原子结束、MySQL 幂等结算、未中标释放、赢家抵扣/罚没、取消恢复及启动恢复。
- 15 分钟截止、3 分钟保护、默认成功模拟支付、受控处理中/失败模式、迟到成功退款及 `status + version` CAS。
- 用户端报名/出价/倒计时/支付体验和管理端规则锁定/零报名警告/订单状态展示。
- Redis AOF `appendonly yes`、`appendfsync everysec` 与持久卷部署模板。

### 14.2 本轮实测证据

- `PaymentRaceIT` 显式执行：1 个测试通过，内部运行 25 轮双线程支付成功/保护期关闭竞争；测试真实运行 `PaymentServiceImpl` 与 `DepositSettlementServiceImpl`，并直接断言每轮只写一条 `DEPOSIT_OFFSET` 或 `DEPOSIT_FORFEIT` 流水。去掉原子 CAS 的 RED 变体实际捕获到双终态动作，旧的 recording fake 又被新增流水断言以 0 条实际流水拒绝。
- `mvn -f server/pom.xml test`：`dy-service` 126 个、`dy-api` 2 个测试通过，0 失败、0 错误、0 跳过。
- `mvn -f server/pom.xml package`：同一 128 个测试通过，五个 Maven reactor 模块构建成功。
- 用户端：2 个测试文件、26 个测试通过，ESLint 与生产构建通过。
- 管理端：1 个测试文件、7 个测试通过，ESLint 与生产构建通过。
- `RedisBidAdjudicatorIT` 显式定向编译成功；50 并发场景会按 Stream ID 顺序逐条断言 `version=1..50`、`amountCents=10100..15000` 和 50 个唯一 `requestId`。默认未设置 `redis.it=true` 时整类按设计跳过（Surefire 报告 1 个容器级 skip）。

### 14.3 环境受限验证

- 当前机器没有 Docker、`redis-server` 或 `redis-cli`，也没有外部隔离 Redis 配置，因此未运行真实 Redis Lua；不能将默认 skip 表述为真实集成通过。
- 当前只有 MySQL 客户端，没有获批隔离测试库；没有读取真实 `application.yml` 凭据或写入用户业务库。`PaymentRaceIT` 是真实服务代码配合线程安全 CAS 替身的并发合同，不替代 Spring 事务/MySQL 隔离级别集成测试。
- 当前 Codex 环境没有可用浏览器，未进行交互或截图视觉验收。管理端冻结保证金合计仍明确显示为 `registrationCount × depositAmount` 估算值，后端尚未提供持久化聚合字段。

详细部署、API、手工验收和 opt-in Redis 测试命令见 `docs/auction-registration-payment-test-checklist.md`。
