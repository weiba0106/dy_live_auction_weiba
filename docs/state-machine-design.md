# 竞拍状态机设计文档

## 一、设计模式：状态模式（State Pattern）

6 个类，职责分散，新增状态不碰老代码。

```
dy-service/.../service/auction/
├── AuctionService.java              ← 对外接口
├── state/
│   ├── AuctionState.java            ← 状态接口（4个 default 方法，默认抛异常）
│   ├── PendingState.java            ← 待开始
│   ├── ActiveState.java             ← 竞拍中
│   ├── EndedState.java              ← 已结束/流拍（终态）
│   ├── SoldState.java               ← 已成交（终态）
│   ├── CancelledState.java          ← 已取消（终态）
│   └── AuctionStateMachine.java     ← 状态机（从 item.status resolve + 委托执行）
└── impl/
    └── AuctionServiceImpl.java      ← 业务实现（5 条规则 + 事务 + 事件发布）
```

---

## 二、核心机制：不存 currentState

```java
// 错误做法（demo 常见写法）
class StateMachine {
    private State currentState;  // ← 存一个字段
    void start() { currentState = currentState.start(); }
}
// 问题：多线程下 currentState 可能不是最新，数据错乱

// 正确做法（本项目的实现）
public void start(AuctionItem item) {
    AuctionState current = resolve(item.getStatus());  // 每次从 DB 读最新值
    AuctionState next = current.start(item);            // 委托执行
}
// 好处：天然线程安全，不需要加锁
```

---

## 三、状态流转图

```
                    start()
      待开始(1) ──────────────→ 竞拍中(2)
         │                         │
         │ cancel()          ┌─────┴─────┐
         ↓                   │           │
      已取消(5)          end()      cancel()
                           │           │
                      ┌────┴────┐      ↓
                      │         │   已取消(5)
                 有出价?    无出价?
                      │         │
                      ↓         ↓
                  已成交(4)  已结束(3)
                   (终态)     (终态)
```

---

## 四、状态接口与实现

### 4.1 AuctionState 接口

```java
public interface AuctionState {
    default AuctionState start(AuctionItem item) {
        throw new IllegalStateException("当前状态不允许开始竞拍");
    }
    default AuctionState cancel(AuctionItem item, String reason) {
        throw new IllegalStateException("当前状态不允许取消竞拍");
    }
    default AuctionState end(AuctionItem item) {
        throw new IllegalStateException("当前状态不允许结束竞拍");
    }
    int code();  // 数据库 TINYINT 值
}
```

**设计理由**：接口中 3 个方法全部用 `default` 抛异常。每个子类只 override 自己允许的那个方法。不允许的操作自动抛异常，零遗漏。

### 4.2 PendingState（待开始，code=1）

允许操作：
- `start()` → 设置 startTime/plannedEndTime/actualEndTime，状态变为 `2`
- `cancel(reason)` → 写入取消原因，状态变为 `5`

### 4.3 ActiveState（竞拍中，code=2）

允许操作：
- `cancel(reason)` → 写入取消原因，状态变为 `5`
- `end()` → 判断是否有出价者 → 有则状态变为 `4`，无则状态变为 `3`

### 4.4 终态（code=3/4/5）

EndedState（流拍）、SoldState（成交）、CancelledState（取消）——这三个状态不 override 任何方法，所有操作自动抛异常。

---

## 五、AuctionStateMachine 状态机

```java
public class AuctionStateMachine {

    // Map: code → 状态对象（单例）
    private static final Map<Integer, AuctionState> STATE_MAP = Map.of(
            1, PendingState.INSTANCE,
            2, ActiveState.INSTANCE,
            3, EndedState.INSTANCE,
            4, SoldState.INSTANCE,
            5, CancelledState.INSTANCE
    );

    // code 转状态对象
    public static AuctionState resolve(int statusCode) { ... }

    // 三个操作方法，逻辑完全一致: resolve → delegate → log
    public void start(AuctionItem item) { ... }
    public void cancel(AuctionItem item, String reason) { ... }
    public void end(AuctionItem item) { ... }

    // 出价前置判断（不出价不叫"状态转换"，但需要校验状态）
    public boolean canBid(AuctionItem item) {
        return item.getStatus() == ActiveState.INSTANCE.code();
    }
}
```

---

## 六、完整操作流程

### 6.1 主播启动竞拍

```
POST /api/auction/{id}/start
  │
  ▼
AuctionServiceImpl.startAuction(1L)
  ├── mustGet(1L) → 查出 item (status=1, 待开始)
  ├── stateMachine.start(item)
  │     ├── resolve(1) → PendingState.INSTANCE
  │     └── PendingState.start(item)
  │           ├── startTime = now
  │           ├── plannedEndTime = now + durationMinutes
  │           ├── actualEndTime = plannedEndTime
  │           ├── status = 2
  │           └── return ActiveState.INSTANCE
  ├── auctionItemMapper.updateById(item) → 落库
  └── publishEvent(AuctionStatusChangeEvent) → 监听者自动响应
```

### 6.2 用户出价

```
placeBid(itemId=1, userId=5, amount=200)
  │
  ├── (1) mustGet → 查出 item (status=2, currentPrice=150, increment=50)
  │
  ├── (2) validateAuctionActive(item)
  │       stateMachine.canBid(item) → status == 2? ✓
  │
  ├── (3) validateIncrement(150, 200, 50)
  │       200 >= 150 + 50 → 通过 ✓
  │       如果是 180 → 抛异常"加价幅度不符合规则"
  │
  ├── (4) validateMaxPrice(200, maxPrice=1000)
  │       200 < 1000 → 通过 ✓
  │
  ├── (5) handleDelay(item)
  │       距离结束剩 5 秒, delaySeconds=10
  │       5 <= 10 → actualEndTime 往后推 10 秒
  │
  ├── (6) 更新: currentPrice=200, currentBidderId=5, bidCount+1 → 落库
  │
  └── (7) 封顶价判断
          200 < 1000 → 不触发
          如果 amount=1000 → 自动调 endAuction(1L)
```

### 6.3 竞拍自然结束

```
@Scheduled(fixedRate=1000)  ← 每秒执行
checkEndingAuctions()
  ├── 查 status=2 且 actualEndTime <= now 的 item
  └── 对每个 item 调 endAuction()
        ├── stateMachine.end(item)
        │     └── ActiveState.end(item)
        │           ├── currentBidderId != null → status=4(Sold)
        │           └── currentBidderId == null → status=3(Ended)
        ├── updateById(item) → 落库
        └── publishEvent → 订单/通知监听者响应
```

---

## 七、5 条规则的实现位置

| 规则 | 实现方法 | 说明 |
|------|---------|------|
| 0元起拍 | — | 数据库 `start_price` 字段默认 0，无需额外逻辑 |
| 加价幅度 | `validateIncrement()` | 新出价 ≥ 当前价 + 步长，否则抛异常 |
| 封顶价 | `validateMaxPrice()` + `endAuction()` | 不允许超出封顶价；**达到**封顶价自动触发成交 |
| 自动延时 | `handleDelay()` | 结束前 N 秒出价 → actualEndTime 往后推 N 秒 |
| 异常取消 | `cancelAuction()` → `stateMachine.cancel()` | 主播手动取消，记录原因到 cancel_reason |

---

## 八、扩展指南

**新增一个状态**（比如"暂停"PAUSED=6）：
1. 新建 `PausedState implements AuctionState`，override 允许的操作
2. 在 `STATE_MAP` 中加一行 `6, PausedState.INSTANCE`
3. 在 `PendingState` 或 `ActiveState` 中加对应的 resume 转换
4. 完成——不碰其他状态类

**新增一条规则**：
1. 在 `AuctionServiceImpl` 中加一个 `private void validateXxx()` 方法
2. 在 `placeBid()` 中调用它
3. 完成——不影响其他规则

**新增副作用**：
1. 写一个 `@EventListener` 监听 `AuctionStatusChangeEvent`
2. 完成——零侵入竞拍核心代码
