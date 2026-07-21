# 亮点 / 创新点

## 1. 状态模式驱动的竞拍引擎——规则与状态解耦，副作用事件化

不同于常见的 `if/else` 状态判断，整套竞拍生命周期由 **6 个状态类**（状态模式）接管。

### 设计

```
AuctionState (interface)
  ├── PendingState    → 允许 start() / cancel()
  ├── ActiveState     → 允许 end() / cancel()
  ├── EndedState      → 终态
  ├── SoldState       → 终态
  └── CancelledState  → 终态
```

- 每个状态只实现自己允许的操作，不允许的操作自动抛异常，零遗漏
- 新增状态只需加一个类 + 在 `STATE_MAP` 中注册一行，不碰其他代码
- 5 条竞拍规则（起拍价、加价幅度、封顶价、延时、取消）分散在独立的 `validateXxx()` 方法中，修改一条不影响其他

### 副作用解耦

```java
// 竞拍结束后 —— 核心代码只做状态变更 + 发布事件
stateMachine.end(item);
auctionItemMapper.updateById(item);
eventPublisher.publishEvent(new AuctionStatusChangeEvent(...));

// 订单监听器 —— 零侵入
@EventListener
public void onAuctionSold(AuctionStatusChangeEvent event) {
    if (event.getNewStatus() == 4) orderService.createOrder(...);
}

// 通知监听器 —— 同上
@EventListener
public void onAuctionEnd(AuctionStatusChangeEvent event) {
    if (event.getNewStatus() == 3 || event.getNewStatus() == 4)
        notificationService.notifyAuctionEnd(...);
}
```

新增一种副作用（如"竞拍结束发短信"）只需写一个新的 `@EventListener`，核心竞拍代码一行不动。

### 隐蔽 Bug 修复

同一 `@Transactional` 内，`placeBid` 更新价格后调用 `endAuction(itemId)` → `endAuction` 内部 `selectById` 命中 MyBatis 一级缓存 → 拿到旧数据 → `updateById` 把当前价踩回起始价。

```java
// Before: selectById 拿到缓存的旧 currentPrice
public void endAuction(Long itemId) {
    AuctionItem item = mustGet(itemId);  // ← 一级缓存！
    auctionItemMapper.updateById(item);   // ← 价格被踩回 0
}

// After: 直接传已修改的对象
private void doEndAuction(AuctionItem item) {
    auctionItemMapper.updateById(item);   // ← currentPrice 正确
}
```

---

## 2. Redis 可选架构 + 自动降级——高性能与高可用的折中

大多数竞拍系统将 Redis 作为强依赖——Redis 宕机则系统瘫痪。本项目采用 **"先努力用，用不了就跳过"** 的降级策略。

### 分布式锁降级

```java
RLock lock = null;
try {
    lock = redissonClient.getLock("lock:bid:" + itemId + ":" + userId);
    if (!lock.tryLock(0, 3, TimeUnit.SECONDS)) throw BizException(...);
} catch (Exception e) {
    log.warn("Redis 不可用，跳过锁保护继续出价");
}
// Redis 挂了也继续执行，无锁保护但出价走通
```

### 缓存降级

```java
public <T> T getOrLoad(String key, Class<T> type, Duration ttl, Supplier<T> dbLoader) {
    try {
        T cached = redissonClient.getBucket(key).get();
        if (cached != null) return cached;       // 命中
    } catch (Exception e) {
        log.warn("Redis 读缓存失败，回退 DB");      // 降级
    }
    T data = dbLoader.get();                       // 回源 DB
    try {
        redissonClient.getBucket(key).set(data, ttl);
    } catch (Exception e) {
        log.warn("Redis 写缓存失败");               // 降级
    }
    return data;
}
```

### 排行榜降级

```java
try {
    redissonClient.getScoredSortedSet("auction:" + itemId + ":ranking")
            .add(amount.doubleValue(), userId.toString());
} catch (Exception e) {
    log.error("排行榜更新失败");  // 仅记日志，不影响出价
}
```

### 对比同类方案

| 方案 | 出价可用性 | 锁保护 | 缓存 | 排行榜 |
|------|:---:|:---:|:---:|:---:|
| 强依赖 Redis | 0%（Redis 宕机全挂） | ✓ | ✓ | ✓ |
| **本项目** | **100%（降级走 DB）** | **Redis 正常时有** | **透明降级** | **降级不报错** |

---

## 3. 内存级在线人数追踪——零外部依赖、去重、房间隔离

在线人数统计通常依赖 Redis Set 或第三方服务。本项目用 **纯内存 `ConcurrentHashMap`**，50 行代码实现。

### 数据结构

```java
// sessionId → roomId       退出时反查房间
private final Map<String, Long> sessionRoom = new ConcurrentHashMap<>();

// roomId → Set<sessionId>  按房间统计人数
private final Map<Long, Set<String>> roomSessions = new ConcurrentHashMap<>();
```

### 去重机制

SockJS 在长轮询模式下会发多次 SUBSCRIBE 帧维持订阅状态，每帧触发一次 `SessionSubscribeEvent`。

```java
public void userJoined(String sessionId, Long roomId) {
    Long existingRoom = sessionRoom.get(sessionId);
    if (existingRoom != null) {
        if (existingRoom.equals(roomId)) return;  // 同一房间，忽略重复帧
        roomSessions.get(existingRoom).remove(sessionId);  // 换房，先移除旧数据
    }
    sessionRoom.put(sessionId, roomId);
    roomSessions.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
}
```

### 数据源统一

| 端 | 更新方式 | 数据源 |
|------|---------|------|
| 首页卡片 | 5 秒轮询 `GET /api/rooms` | `OnlineUserTracker.getOnlineCount()` |
| 房间内 | WebSocket 实时推送 `ONLINE` 事件 | 同上 |

首页和房间内读取**同一个** `OnlineUserTracker`，不存在数据不一致。

### 对比同类方案

| 方案 | 依赖 | 链路 | 问题 |
|------|------|------|------|
| Redis Set | Redis 服务 | 进房 SADD + 退房 SREM + 首页 SCARD | 需维护 Redis，多一次网络 IO |
| 假数据 | 无 | 前端写死 "2.3k 人气" | 不是真实数据，演示效果差 |
| **本项目** | **零外部** | **WS 事件驱动 + 内存 Map** | **真实连接数，无额外依赖** |

---

## 4. 无状态状态机——每次从数据源解析，天然线程安全

大多数状态模式教程会在状态机内部存一个可变字段：

```java
// 常规做法 —— 有状态的机
class StateMachine {
    private State currentState;  // ❌ 存了一个可变字段

    void start() {
        currentState = currentState.start();  // 多线程下可能读到过期数据
    }
}
```

两个线程同时操作：线程 A 读到 `currentState = ACTIVE`，线程 B 调了 `cancel()` 把数据库改成 `CANCELLED`。线程 A 拿着过期状态继续 `end()`——竞拍关了还能结束，数据错乱。

### 本项目的实现

```java
public class AuctionStateMachine {

    // 状态对象是单例，无任何可变字段
    private static final Map<Integer, AuctionState> STATE_MAP = Map.of(
            1, PendingState.INSTANCE,
            2, ActiveState.INSTANCE,
            3, EndedState.INSTANCE,
            4, SoldState.INSTANCE,
            5, CancelledState.INSTANCE
    );

    public void start(AuctionItem item) {
        AuctionState current = resolve(item.getStatus());  // 从 item 实时解析，不从字段读
        AuctionState next = current.start(item);            // 委托给状态对象
    }

    static AuctionState resolve(int statusCode) {
        return STATE_MAP.get(statusCode);
    }
}
```

**每次操作都从 `item.status`（数据库最新值）重新解析当前状态**。状态对象是 immutable 单例，不存任何可变字段。

### 为什么天然线程安全

| 方案 | 状态来源 | 并发问题 | 需要同步 |
|------|---------|---------|:---:|
| 存 `currentState` 字段 | 内存中的上一个值 | 线程 A 和 B 看到不同的状态 | 需要 `synchronized` |
| **本项目** | `item.getStatus()` 从 DB 读 | 每次读取的都是 `@Transactional` 隔离下的最新值 | **不需要** |

出价时 `item` 是从数据库刚查出来的，`item.getStatus()` 是当前事务的视图。状态机内部没有任何可变字段需要保护——不需要 `synchronized`、不需要 `AtomicReference`、不需要 `volatile`。

### 扩展性

新增一个状态只需两步：

```java
// 1. 新建一个状态类
public class PausedState implements AuctionState {
    static final PausedState INSTANCE = new PausedState();
    @Override public AuctionState resume(AuctionItem item) { ... }
    @Override public int code() { return 6; }
}

// 2. STATE_MAP 加一行
6, PausedState.INSTANCE
```

不碰任何已有状态类，不碰业务逻辑代码。
