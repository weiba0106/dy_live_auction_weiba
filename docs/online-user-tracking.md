# 在线人数统计 —— 完整逻辑讲解

## 一、架构总览

```
┌─────────────────────────────────────────────────────────┐
│                     前端                                 │
│                                                         │
│   首页(RoomsPage)              房间详情(RoomDetail)       │
│   ┌──────────────┐            ┌──────────────────┐      │
│   │ 5秒轮询 REST  │            │ SockJS + StompJS │      │
│   │ GET /api/rooms│            │ /topic/auction/N │      │
│   └──────┬───────┘            └────────┬─────────┘      │
│          │                            │                 │
└──────────┼────────────────────────────┼─────────────────┘
           │                            │
           ▼                            ▼
┌──────────────────────────────────────────────────────────┐
│                   后端                                    │
│                                                          │
│  RoomController.list()    WebSocketEventListener          │
│  (REST)                   (监听订阅/断连事件)               │
│       │                           │                      │
│       └──────────┬────────────────┘                      │
│                  ▼                                       │
│         OnlineUserTracker                                │
│  ┌────────────────────────────────────┐                  │
│  │ sessionRoom: Map<sessionId, roomId>│ ← 记录谁在哪个房   │
│  │ roomSessions: Map<roomId, Set<id>>│ ← 每个房有谁       │
│  └────────────────────────────────────┘                  │
└──────────────────────────────────────────────────────────┘
```

### 两个数据结构

| Map | Key | Value | 作用 |
|-----|-----|-------|------|
| `sessionRoom` | `sessionId` (字符串) | `roomId` | 快速查某个连接在哪个房间 |
| `roomSessions` | `roomId` | `Set<sessionId>` | 快速查某个房间有多少连接 |

**为什么两个 Map？** 退出时只知道 `sessionId`（WebSocket 断开只给 sessionId），需要从 `sessionRoom` 反查 roomId 才能更新 `roomSessions`。

---

## 二、用户进入房间 —— 完整流程

```plantuml
@startuml
actor 用户 as User
participant "浏览器\nSockJS+StompJS" as Client
participant "Spring WebSocket\n/ws" as WS
participant "WebSocketEventListener" as Listener
participant "OnlineUserTracker" as Tracker
participant "SimpMessagingTemplate" as SMT

== 1. 建立连接 ==
User -> Client: 打开 /room/1 页面
Client -> WS: new SockJS("/ws")
WS --> Client: 连接建立，分配 sessionId="abc123"
Client -> WS: Stomp.over(sock).connect({})
WS --> Client: CONNECTED

== 2. 订阅房间频道 ==
Client -> WS: SUBSCRIBE /topic/auction/1
note right: StompJS 发送 SUBSCRIBE 帧
WS -> Listener: SessionSubscribeEvent(sessionId="abc123", destination="/topic/auction/1")

== 3. 计数 +1 ==
Listener -> Listener: 解析 roomId = 1
Listener -> Tracker: userJoined("abc123", 1)

Tracker -> Tracker: sessionRoom.get("abc123") → null
note right: 第一次进来，不存在，正常 +1
Tracker -> Tracker: sessionRoom.put("abc123", 1)
Tracker -> Tracker: roomSessions[1].add("abc123")
note right: roomSessions: {1: {"abc123"}}

== 4. 广播在线人数 ==
Listener -> SMT: convertAndSend("/topic/auction/1",\n{type:"ONLINE", count:1, roomId:1})
SMT --> Client: 推送 {count:1}

@enduml
```

---

## 三、Bug 的根源：为什么 SockJS 会发多次 SUBSCRIBE？

```plantuml
@startuml
participant "浏览器" as Client
participant "Spring WS" as WS
participant "EventListener" as EL
participant "OnlineUserTracker" as OT

== SockJS 连接建立阶段 ==
Client -> WS: GET /ws/info (握手)
Client -> WS: POST /ws/.../xhr_send (发送 CONNECT 帧)
WS --> Client: CONNECTED

== 问题：SockJS 的心跳机制触发了额外的 SUBSCRIBE ==
Client -> WS: SUBSCRIBE /topic/auction/1
WS -> EL: SessionSubscribeEvent #1
EL -> OT: userJoined("abc123", 1)
OT -> OT: count = 1

... SockJS 维持连接，内部发送心跳帧 ...

Client -> WS: SUBSCRIBE /topic/auction/1  (再次发送!)
note right: SockJS 在某些传输模式下\n会重复发送 SUBSCRIBE 帧\n来维持订阅状态
WS -> EL: SessionSubscribeEvent #2
EL -> OT: userJoined("abc123", 1)
OT -> OT: count = 2  ← BUG! 同一 session 被重复计数

... 可能还有第三次、第四次 ...
Client -> WS: SUBSCRIBE /topic/auction/1
WS -> EL: SessionSubscribeEvent #3
EL -> OT: userJoined("abc123", 1)
OT -> OT: count = 3

@enduml
```

**SockJS 的传输机制**：SockJS 在 WebSocket 不可用时回退到 XHR 长轮询。在长轮询模式下，为了维持"订阅"的语义，每次 HTTP 轮询请求都可能附带 SUBSCRIBE 帧。Spring 的 `SessionSubscribeEvent` 对每一帧都触发一次。

---

## 四、修复：去重逻辑

```java
public void userJoined(String sessionId, Long roomId) {
    // ① 检查是否已经在追踪中
    Long existingRoom = sessionRoom.get(sessionId);

    if (existingRoom != null) {
        // ② 同一房间 → 忽略（SockJS 重复帧）
        if (existingRoom.equals(roomId)) return;

        // ③ 换了房间 → 先从旧房间移除（兜底逻辑，实际不会出现）
        Set<String> oldSessions = roomSessions.get(existingRoom);
        if (oldSessions != null) {
            oldSessions.remove(sessionId);
            if (oldSessions.isEmpty()) roomSessions.remove(existingRoom);
        }
    }

    // ④ 正常计数 +1
    sessionRoom.put(sessionId, roomId);
    roomSessions.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
}
```

```plantuml
@startuml
actor "SockJS" as Sock
participant "EventListener" as EL
participant "OnlineUserTracker" as OT

== 第一次 SUBSCRIBE ==
Sock -> EL: SessionSubscribeEvent#1
EL -> OT: userJoined("abc123", 1)
OT -> OT: sessionRoom.get("abc123") → null   ← 不存在
OT -> OT: 正常 +1，count = 1

== 第二次 SUBSCRIBE（SockJS 心跳） ==
Sock -> EL: SessionSubscribeEvent#2
EL -> OT: userJoined("abc123", 1)
OT -> OT: sessionRoom.get("abc123") → 1      ← 已在房间 1
OT -> OT: existingRoom.equals(roomId) → true
OT -> OT: return;  ← 直接跳过，不加 1

== 第三次 SUBSCRIBE ==
Sock -> EL: SessionSubscribeEvent#3
EL -> OT: userJoined("abc123", 1)
OT -> OT: return;  ← 再次跳过

note right: count 始终 = 1 ✓

@enduml
```

---

## 五、用户退出 —— 断开连接

```plantuml
@startuml
actor 用户 as User
participant "浏览器" as Client
participant "Spring WS" as WS
participant "EventListener" as EL
participant "OnlineUserTracker" as OT
participant "SimpMessagingTemplate" as SMT

== 关闭页面 ==
User -> Client: 关闭标签页
Client -> Client: React useEffect 清理\nstompClient.disconnect()
WS -> EL: SessionDisconnectEvent(sessionId="abc123")

EL -> OT: userLeft("abc123")

OT -> OT: sessionRoom.remove("abc123") → 1
note right: 查到是在房间 1
OT -> OT: roomSessions[1].remove("abc123")
OT -> OT: roomSessions[1] 为空 → 删除

EL -> EL: 拿到 roomId=1
EL -> SMT: convertAndSend("/topic/auction/1",\n{type:"ONLINE", count:0, roomId:1})

@enduml
```

---

## 六、首页轮询 vs 房间内实时

```plantuml
@startuml
box "首页" #LightYellow
  participant "RoomsPage" as Home
end box
box "房间详情" #LightBlue
  participant "RoomDetail" as Room
end box
participant "OnlineUserTracker" as OT

== 首页：5 秒轮询 ==
Home -> Home: 每 5 秒
Home -> OT: GET /api/rooms → 返回含 online 字段的列表
OT --> Home: [{id:1, online:3}, {id:2, online:1}]
Home -> Home: 更新卡片上的人数

== 房间内：WebSocket 实时 ==
Room -> Room: 页面加载时
Room -> OT: GET /api/rooms/1/online → 拿到初始值
Room -> Room: 订阅 /topic/auction/1
Room -> Room: 收到 {type:"ONLINE", count:N}\n→ 立即更新显示

note over Home, OT
  首页最多延迟 5 秒看到人数变化。
  房间内几乎实时（毫秒级）。
  两者都是从同一个 OnlineUserTracker 读数据。
end note

@enduml
```

---

## 七、为什么首页用轮询而不是 WebSocket？

| 方式 | 首页 WS | 首页轮询（当前方案） |
|------|---------|-------------------|
| 连接数 | 首页 N 个用户 × N 个 WS = 爆炸 | 每个用户 0 个 WS 连接 |
| 计数干扰 | 连/断触发事件，干扰房间计数 | 不连 WS，零干扰 |
| 数据一致性 | WS 消息送达时机不一致 | 同一时间点拉 REST，天然一致 |
| 实时性 | 毫秒级 | 最多 5 秒延迟 |
| 简单度 | 复杂（需要去重、防重复帧等） | 极其简单 |

首页用户没有"在房间内"，不应该被计入任何房间的在线人数。所以首页不需要 WS 连接——REST 轮询 5 秒一次足够。

---

## 八、关键设计决策总结

| 决策 | 理由 |
|------|------|
| 两个 Map 结构 | 退出时只有 sessionId，需要反查 roomId |
| `userJoined` 去重 | SockJS 可能发多次 SUBSCRIBE 帧 |
| 首页用轮询 | 首页用户不影响房间计数，5 秒延迟可接受 |
| 房间内用 WS | 进/出立刻反映，毫秒级实时 |
| `ConcurrentHashMap` | 多线程安全，无需额外加锁 |
| `ConcurrentHashMap.newKeySet()` | 线程安全的 Set，适合高并发 |
