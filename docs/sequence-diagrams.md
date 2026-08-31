# 直播竞拍系统 - 关键接口 UML 时序图

> 使用 PlantUML 语法，可在 [plantuml.com](https://www.plantuml.com) 或 VSCode PlantUML 插件中渲染

---

## 〇、系统架构图

```plantuml
@startuml
!define DARK_COLOR #1a1a2e
!define PRIMARY_COLOR #fe2c55
!define DB_COLOR #336791
!define CACHE_COLOR #dc382d

skinparam componentBackgroundColor DARK_COLOR
skinparam componentBorderColor #444
skinparam arrowColor #888
skinparam defaultFontColor #eee

title 直播竞拍系统架构图

package "前端层" {
  component "主播管理后台\nReact + Ant Design 5\n:3000" as AdminUI
  component "用户竞拍端\nReact + Ant Design 5\n:4000" as UserUI
  component "SockJS + StompJS\n(WebSocket 客户端)" as WSClient
}

package "网关层" {
  component "JWT AuthFilter\n(白名单 + 角色鉴权)" as JWTFilter
  component "REST Controller\n(Admin + User)" as Controller
  component "WebSocket\nSTOMP Broker" as STOMPBroker
}

package "业务服务层（dy-service）" {
  component "AuctionService\n(出价 + 状态机 + 规则校验)" as AuctionSvc
  component "OrderService\n(订单生成 + 支付)" as OrderSvc
  component "LiveRoomService\n(直播间 CRUD + 开播/下播)" as RoomSvc
  component "NotificationService\n(消息持久化)" as NotifySvc
  component "AuthService\n(登录 + 注册 + JWT)" as AuthSvc
  component "CacheService\n(Cache-Aside 通用缓存)" as CacheSvc

  component "AuctionStateMachine\n状态模式\nPending/Active/Ended/Sold/Cancelled" as StateMachine
  component "AuctionWsBroadcaster\n(SimpMessagingTemplate)" as WsBroadcaster
}

package "事件驱动层" {
  component "AuctionStatusChangeEvent\n(Spring Event)" as AuctionEvent
  component "OrderListener\n@EventListener\n(SOLD → 生成订单)" as OrderListener
  component "NotificationListener\n@EventListener\n(状态变更 → 推送通知)" as NotifyListener
  component "AuctionScheduler\n@Scheduled 1s\n(扫描到期竞拍)" as Scheduler
}

package "数据持久层（dy-dao）" {
  component "MyBatis-Plus Mapper\n(User/Auction/Bid/Order/...)" as Mapper
  database "MySQL 8.0\n(持久化存储)" as MySQL
  database "Redis\n(缓存 + 锁 + 排行榜)" as Redis {
    component "Redisson RLock\n(分布式锁)" as RLock
    component "RSortedSet\n(实时排行榜)" as Ranking
    component "RBucket\n(Cache-Aside 缓存)" as Cache
  }
}

package "公共模块（dy-common）" {
  component "Result<T>\n(统一返回体)" as Result
  component "BizException\n(业务异常)" as BizEx
  component "ErrorCode\n(错误码枚举)" as ErrCode
  component "BaseEntity\n(实体基类)" as BaseEntity
  component "AuctionStatus 等\n(5 个状态枚举)" as Enums
}

' ====== 关系连线 ======

' 前端 -> 网关
AdminUI --> JWTFilter : HTTP / REST
UserUI --> JWTFilter : HTTP / REST
UserUI --> WSClient : WebSocket 升级
WSClient --> STOMPBroker : SUBSCRIBE /topic/auction/{roomId}

' 网关 -> 业务
JWTFilter --> Controller : req.setAttribute(userId, role)
Controller --> AuctionSvc : placeBid/start/end/cancel
Controller --> OrderSvc : createOrder/payOrder
Controller --> RoomSvc : createRoom/startLive/stopLive
Controller --> AuthSvc : login/register

' 业务服务内部
AuctionSvc --> StateMachine : 状态流转
AuctionSvc --> RLock : 出价幂等性
AuctionSvc --> WsBroadcaster : 广播出价/事件
AuctionSvc --> CacheSvc : 读写缓存
AuctionSvc --> AuctionEvent : publishEvent(状态变更)

' 事件驱动
AuctionEvent --> OrderListener : @EventListener
AuctionEvent --> NotifyListener : @EventListener
Scheduler --> AuctionSvc : 每秒扫描到期竞拍

' 数据层
StateMachine --> Mapper : updateById
AuctionSvc --> Mapper : selectById/insert/update
OrderSvc --> Mapper : insert/select
AuthSvc --> Mapper : selectOne/insert
CacheSvc --> Cache : set/get/delete
RLock --> Redis : SET NX PX
Ranking --> Redis : ZADD / ZREVRANGE

' 广播推送
WsBroadcaster --> STOMPBroker : convertAndSend
STOMPBroker --> WSClient : 实时推送 JSON

' 公共模块
Controller --> Result
AuctionSvc --> BizEx
AuctionSvc --> ErrCode
Mapper --> BaseEntity
StateMachine --> Enums

@enduml
```

---

## 一、主播发布竞拍全流程

```plantuml
@startuml
actor 主播 as Host
participant "AuthController" as AC
participant "LiveRoomController" as LRC
participant "AuctionAdminController" as AAC
participant "LiveRoomService" as LRS
participant "AuctionService" as AS
database "MySQL" as DB

== 1. 注册主播 ==
Host -> AC: POST /api/auth/register\n{username,password,nickname,role:1}
AC -> DB: 检查用户名是否已存在
AC -> DB: INSERT users (SHA256密码)
AC --> Host: {token, userId, role:1}

== 2. 创建直播间 ==
Host -> LRC: POST /api/admin/room\n?title=老王翡翠&videoUrl=...
note right: Header: Authorization: Bearer {token}
LRC -> LRS: createRoom(merchantId, title, ...)
LRS -> DB: 检查是否已有直播间（UNIQUE merchant_id）
LRS -> DB: INSERT live_rooms (status=1 未开播)
LRS --> LRC: LiveRoom{id=1, status=1}
LRC --> Host: {id:1, status:1, title:"老王翡翠"}

== 3. 开播 ==
Host -> LRC: POST /api/admin/room/1/start
LRC -> LRS: startLive(1, merchantId)
LRS -> DB: 校验 room.merchant_id == Host
LRS -> DB: UPDATE status = 2 (直播中)
LRS --> LRC: ok
LRC --> Host: success

== 4. 发布竞拍 ==
Host -> AAC: POST /api/admin/auction\n{roomId:1, name:"翡翠手镯", increment:50, ...}
AAC -> AS: createAuction(merchantId, req)
AS -> DB: 校验 room 存在 && status==2 && 属于该主播
AS -> DB: INSERT auction_items (status=1 待开始)
AS --> AAC: AuctionItem{id=10}
AAC --> Host: {id:10, status:1}

== 5. 开始竞拍 ==
Host -> AAC: POST /api/admin/auction/10/start
AAC -> AS: startAuction(10)
AS -> AS: stateMachine.start(item)
note right: PendingState.start(): 设置startTime/endTime
AS -> DB: UPDATE status=2, start_time=now
AS -> AS: publishEvent(AuctionStatusChangeEvent)
AS --> AAC: ok
AAC --> Host: success

@enduml
```

---

## 二、用户出价流程（核心，含 Redis）

```plantuml
@startuml
actor 用户 as User
participant "AuctionUserController" as UC
participant "AuctionService" as AS
participant "StateMachine" as SM
participant "Redisson" as RC
participant "Redis" as Redis
database MySQL as DB

User -> UC: POST /api/auction/10/bid?amount=200
note right: Header: Bearer {token} (userId=5)

UC -> AS: placeBid(10, 5, 200)

== 1. 加载数据 ==
AS -> DB: SELECT auction_items WHERE id=10
DB --> AS: item{status=2, currentPrice=150, increment=50, maxPrice=1000}

== 2. 分布式锁 ==
AS -> RC: getLock("lock:bid:10:5")
RC -> Redis: SET lock:bid:10:5 NX PX 3000
Redis --> RC: OK → tryLock() = true
note right: 同一用户同一拍品\n3秒内只能出一个价

== 3. 五条规则校验 ==
AS -> SM: canBid(item)
SM --> AS: true (status==2 竞拍中)

AS -> AS: validateIncrement(150, 200, 50)
note right: 200 >= 150+50 ✓ 通过

AS -> AS: validateMaxPrice(200, 1000)
note right: 200 < 1000 ✓ 未达封顶价

AS -> AS: validateBalance(5, 200)
note right: 余额充足 ✓

AS -> AS: handleDelay(item)
note right: 距离结束还有5秒 <= delaySeconds(10)\n→ actualEndTime 延后10秒

== 4. 更新数据 ==
AS -> DB: UPDATE auction_items\nSET current_price=200, current_bidder_id=5,\nbid_count=bid_count+1
AS -> DB: INSERT bids (item_id, user_id, amount, bid_time)

== 5. Redis 排行榜 ==
AS -> Redis: ZADD auction:10:ranking user5 200
note right: Sorted Set 按金额降序

== 6. WebSocket 广播 ==
AS -> AS: broadcastBidUpdate(roomId, msg)
AS -> AS: sendOutbidNotification(oldBidder, msg)

== 7. 封顶价判定 ==
AS -> AS: 200 < maxPrice(1000) → 不触发自动成交
note right: 如果 amount >= maxPrice\n→ 自动调 endAuction()

== 8. 解锁 ==
AS -> RC: unlock()
RC -> Redis: DEL lock:bid:10:5

AS --> UC: AuctionItem{currentPrice:200, bidCount:N+1}
UC --> User: {currentPrice:200, ranking:...}

@enduml
```

---

## 三、竞拍结束 + 订单生成流程

```plantuml
@startuml
participant "AuctionScheduler\n(@Scheduled 1s)" as Sched
participant "AuctionService" as AS
participant "StateMachine" as SM
participant "OrderListener\n(@EventListener)" as OL
participant "OrderService" as OS
database MySQL as DB

== 定时扫描 ==
Sched -> DB: SELECT * FROM auction_items\nWHERE status=2 AND actual_end_time <= NOW()
DB --> Sched: [item{id=10, currentBidderId=5}]

== 结束竞拍 ==
Sched -> AS: endAuction(10)
AS -> SM: end(item)
SM -> SM: ActiveState.end(item)
note right: currentBidderId != null → SOLD(4)
SM --> AS: SoldState (status=4, winnerId=5)
AS -> DB: UPDATE auction_items SET status=4, winner_id=5
AS -> AS: publishEvent(AuctionStatusChangeEvent)

== 事件驱动：自动生成订单 ==
OL -> OL: @EventListener 收到事件
OL -> OL: newStatus==4 && winnerId!=null → 生成订单
OL -> OS: createOrder(itemId=10, buyerId=5)

OS -> DB: SELECT auction_items WHERE id=10
DB --> OS: item{merchantId=2, currentPrice=200}
OS -> DB: INSERT orders\n(item_id=10, buyer_id=5, seller_id=2,\nfinal_price=200, status=1 待付款)
OS --> OL: Order{id=100}
OL --> OL: log "订单已生成"

@enduml
```

---

## 四、JWT 认证 + 角色鉴权流程

```plantuml
@startuml
actor 客户端 as C
participant "JwtAuthFilter" as Filter
participant "JwtUtils" as JWT
participant "Controller" as Ctrl

== 登录 ==
C -> Ctrl: POST /api/auth/login\n{username, password}
note right: 在白名单中，Filter 直接放行
Ctrl -> Ctrl: AuthService.login()
note right: 查DB, 验证SHA256密码
Ctrl -> JWT: generateToken(userId, username, role)
JWT --> Ctrl: "eyJhbGciOi..."
Ctrl --> C: {token: "eyJ...", userId:1, role:1}

== 后续请求 ==
C -> Filter: POST /api/admin/auction\nAuthorization: Bearer eyJ...
Filter -> JWT: validateToken(token)
JWT --> Filter: valid
Filter -> JWT: parseToken(token)
JWT --> Filter: {userId:1, role:1}
Filter -> Filter: req.setAttribute("userId", 1)
Filter -> Filter: req.setAttribute("role", 1)
Filter -> Ctrl: chain.doFilter()

Ctrl -> Ctrl: Long userId = (Long) request.getAttribute("userId")
note right: Controller 直接从 request 拿 userId

== 未登录 ==
C -> Filter: POST /api/admin/auction (无 token)
Filter -> JWT: validateToken(null) → false
Filter --> C: 401 {"code":401, "message":"未登录"}

== 白名单路径 ==
C -> Filter: POST /api/auth/register
Filter -> Filter: path.startsWith("/api/auth") → 直接放行
note right: 白名单: /api/auth/login, /api/auth/register,\n/api/health, /ws, swagger page

@enduml
```

---

## 五、状态机内部流转

```plantuml
@startuml
participant "AuctionService" as AS
participant "AuctionStateMachine" as SM
participant "PendingState" as P
participant "ActiveState" as A
participant "SoldState" as S
participant "EndedState" as E
participant "CancelledState" as C

== startAuction ==
AS -> SM: start(item)
SM -> SM: resolve(item.status=1)
SM --> SM: 拿到 PendingState.INSTANCE
SM -> P: start(item)
P -> P: item.startTime=now\nitem.plannedEndTime=now+duration\nitem.actualEndTime=plannedEndTime
P -> P: item.status=2
P --> SM: ActiveState.INSTANCE
SM --> AS: 完成

== endAuction(有出价者) ==
AS -> SM: end(item)
SM -> SM: resolve(item.status=2)
SM --> SM: 拿到 ActiveState.INSTANCE
SM -> A: end(item)
A -> A: currentBidderId!=null→ winnerId=currentBidderId
A -> A: item.status=4
A --> SM: SoldState.INSTANCE
SM -> AS: publishEvent(SOLD事件)

== endAuction(无人出价) ==
SM -> A: end(item)
A -> A: currentBidderId==null
A -> A: item.status=3
A --> SM: EndedState.INSTANCE

== cancelAuction ==
AS -> SM: cancel(item, "商品有问题")
SM -> SM: resolve(item.status=2)
SM -> A: cancel(item, reason)
A -> A: item.cancelReason = "商品有问题"
A -> A: item.status=5
A --> SM: CancelledState.INSTANCE

== 终态保护 ==
AS -> SM: start(item)  // item.status=4
SM -> SM: resolve(4) → SoldState.INSTANCE
SM -> S: start(item)
S -> S: throw IllegalStateException("当前状态不允许开始竞拍")
SM --> AS: 异常抛出

@enduml
```

---

## 六、竞拍状态生命周期总览

```plantuml
@startuml
[*] --> 待开始 : 主播发布
待开始 --> 竞拍中 : startAuction()
待开始 --> 已取消 : cancelAuction()
竞拍中 --> 已成交 : endAuction() 有人出价
竞拍中 --> 已结束 : endAuction() 无人出价
竞拍中 --> 已取消 : cancelAuction()

竞拍中 : validateIncrement()\nvalidateMaxPrice()\nhandleDelay()
竞拍中 : @Scheduled 每秒扫描到期

已成交 --> [*]
已结束 --> [*]
已取消 --> [*]

已成交 : OrderListener 自动生成订单
@enduml
```

---

## 七、主播修改竞拍规则

```plantuml
@startuml
actor 主播 as Host
participant "AuctionAdminController" as AAC
participant "AuctionService" as AS
database MySQL as DB

Host -> AAC: PUT /api/admin/auction/10\n{name:"翡翠手镯(改)", incrementAmount:100, ...}
note right: 只能修改 status=1(待开始)的竞拍

AAC -> AS: updateAuction(10, req)

AS -> DB: SELECT auction_items WHERE id=10
DB --> AS: item{status:1, merchantId:2}

AS -> AS: status != 1 ? 抛异常 "只有待开始的竞拍可以修改规则"

AS -> AS: 更新可修改字段
note right: name, description, images,\nstartPrice, incrementAmount,\nmaxPrice, durationMinutes,\ndelaySeconds

AS -> DB: UPDATE auction_items SET name=..., increment=...
AS --> AAC: ok
AAC --> Host: success

@enduml
```

---

## 八、主播取消竞拍

```plantuml
@startuml
actor 主播 as Host
participant "AuctionAdminController" as AAC
participant "AuctionService" as AS
participant "StateMachine" as SM
participant "ActiveState" as A
database MySQL as DB

Host -> AAC: POST /api/admin/auction/10/cancel\n?reason=商品信息有误
note right: 竞拍中(status=2)或待开始(status=1)可取消

AAC -> AS: cancelAuction(10, "商品信息有误")

AS -> DB: SELECT auction_items WHERE id=10
DB --> AS: item{status:2}

AS -> SM: cancel(item, "商品信息有误")
SM -> SM: resolve(item.status=2) → ActiveState.INSTANCE
SM -> A: cancel(item, reason)
A -> A: item.cancelReason = "商品信息有误"
A -> A: item.status = 5
A --> SM: CancelledState.INSTANCE

AS -> DB: UPDATE auction_items SET status=5, cancel_reason=...

AS -> AS: publishEvent(AuctionStatusChangeEvent)
note right: 如果有监听者（如退款逻辑），自动触发

AS --> AAC: ok
AAC --> Host: success

@enduml
```

---

## 九、主播查看竞拍列表 + 订单列表

```plantuml
@startuml
actor 主播 as Host
participant "AuctionAdminController" as AAC
participant "AuctionService" as AS
participant "OrderMapper" as OM
database MySQL as DB

== 查看我发布的竞拍 ==
Host -> AAC: GET /api/admin/auctions?page=1&size=10
note right: request.getAttribute("userId") → merchantId

AAC -> AS: pageMyAuctions(merchantId, 1, 10)
AS -> DB: SELECT * FROM auction_items\nWHERE merchant_id=2\nORDER BY id DESC LIMIT 10
DB --> AS: IPage<AuctionItem>
AS -> AS: page.convert(AuctionDetailVO::from)
note right: 转换为 VO，附加 statusDesc 等展示字段
AS --> AAC: {total:5, list:[...]}
AAC --> Host: {code:200, data:{total:5, records:[...]}}

== 查看我卖出的订单 ==
Host -> AAC: GET /api/admin/orders

AAC -> OM: selectList(eq(seller_id, merchantId))
OM -> DB: SELECT * FROM orders\nWHERE seller_id=2\nORDER BY id DESC
DB --> OM: [Order{...}, ...]
OM --> AAC: List<Order>
AAC --> Host: {code:200, data:[{id:100, finalPrice:200, status:1}, ...]}

@enduml
```

---

## 十、主播下播

```plantuml
@startuml
actor 主播 as Host
participant "LiveRoomController" as LRC
participant "LiveRoomService" as LRS
database MySQL as DB

Host -> LRC: POST /api/admin/room/1/stop

LRC -> LRS: stopLive(1, merchantId)

LRS -> DB: SELECT * FROM live_rooms WHERE id=1
DB --> LRS: room{merchantId:2, status:2}

LRS -> LRS: room.merchantId != merchantId ? → 403 无权操作
LRS -> LRS: room.status != 2 ? → 400 未在直播中

LRS -> DB: UPDATE live_rooms SET status=3
LRS --> LRC: ok
LRC --> Host: success

note over Host: 下播后不能再创建新竞拍

@enduml
```

---

## 十一、用户浏览直播间拍品列表

```plantuml
@startuml
actor 用户 as User
participant "AuctionUserController" as UC
participant "AuctionService" as AS
database MySQL as DB

User -> UC: GET /api/room/1/auctions

UC -> AS: listByRoom(1)

AS -> DB: SELECT * FROM auction_items\nWHERE room_id=1\nORDER BY id DESC
DB --> AS: [item1, item2, item3]

AS -> AS: stream.map(AuctionDetailVO::from)
note right: 转换为 VO，过滤敏感数据

AS --> UC: List<AuctionDetailVO>
UC --> User: [{id:10, name:"翡翠手镯", currentPrice:200, bidCount:3, status:2}, ...]

note over User: 前端按 status 分 tab:\n竞拍中 / 即将开始 / 已结束

@enduml
```

---

## 十二、用户查看拍品详情

```plantuml
@startuml
actor 用户 as User
participant "AuctionUserController" as UC
participant "AuctionService" as AS
database MySQL as DB

User -> UC: GET /api/auction/10

UC -> AS: getDetail(10)

AS -> DB: SELECT * FROM auction_items WHERE id=10
DB --> AS: item{id:10, name:"翡翠手镯", currentPrice:200, currentBidderId:5, ...}

AS -> AS: AuctionDetailVO.from(item)
note right: 附加展示信息:\n- 当前最高出价者昵称\n- 距离结束倒计时\n- 状态描述

AS --> UC: AuctionDetailVO
UC --> User: {name:"翡翠手镯", currentPrice:200, status:2,\n  actualEndTime:"2026-06-06 18:00:00",\n  bidCount:3, incrementAmount:50, ...}

note over User: 前端根据详情渲染:\n- 倒计时组件\n- 出价按钮\n- 当前排名

@enduml
```

---

## 十三、用户查看出价记录

```plantuml
@startuml
actor 用户 as User
participant "AuctionUserController" as UC
participant "BidMapper" as BM
database MySQL as DB

User -> UC: GET /api/user/bids

UC -> UC: Long userId = (Long) request.getAttribute("userId")

UC -> BM: selectList(eq(user_id, userId), orderByDesc(id))

BM -> DB: SELECT * FROM bids\nWHERE user_id=5\nORDER BY id DESC
DB --> BM: [Bid{id:50, itemId:10, amount:200, bidTime:...}, ...]

BM --> UC: List<Bid>

UC --> User: [{id:50, itemId:10, amount:200,\n  bidTime:"2026-06-06 17:30:00.123", isValid:1}, ...]

note over User: 前端展示:\n- 拍品名称（需关联查询）\n- 出价金额\n- 出价时间（毫秒精度）\n- 是否有效（isValid）

@enduml
```

---

## 十四、封顶价自动成交流程

```plantuml
@startuml
actor 用户 as User
participant "AuctionService" as AS
participant "StateMachine" as SM
participant "OrderListener" as OL
database MySQL as DB

User -> AS: placeBid(10, 5, 1000)
note right: maxPrice = 1000, 出价正好等于封顶价

AS -> DB: SELECT auction_items WHERE id=10
DB --> AS: item{currentPrice:800, maxPrice:1000}

== 校验通过 ==
AS -> AS: validateIncrement(800, 1000, 50) ✓
AS -> AS: validateMaxPrice(1000, 1000) ✓ (允许等于封顶价)

== 更新出价 ==
AS -> DB: UPDATE current_price=1000, current_bidder_id=5

== 达到封顶价，自动成交 ==
AS -> AS: amount(1000) >= maxPrice(1000)\n→ 自动调 endAuction(10)

AS -> SM: end(item)
SM -> SM: ActiveState.end(item)\nwinnerId = currentBidderId
SM --> AS: SoldState.INSTANCE

AS -> DB: UPDATE status=4, winner_id=5
AS -> AS: publishEvent(SOLD事件)

== 生成订单 ==
OL -> OL: @EventListener\nnewStatus==4 && winnerId!=null
OL -> DB: INSERT orders (item_id=10, buyer_id=5,\nseller_id=2, final_price=1000, status=1)

AS --> User: 竞拍已成交
note over User: 封顶价触发的成交\n比倒计时结束更早

@enduml
```

---

## 十五、WebSocket 出价广播完整链路

```plantuml
@startuml
actor 用户A as UA
actor 用户B as UB
participant "AuctionUserController\n(REST)" as UC
participant "AuctionService" as AS
participant "AuctionWsBroadcaster" as BC
participant "SimpMessagingTemplate" as SMT
participant "STOMP Broker" as STOMP

== 用户A通过REST出价 ==
UA -> UC: POST /api/auction/10/bid?amount=200
UC -> AS: placeBid(10, A, 200)
AS -> AS: 5条规则校验 ✓
AS -> AS: UPDATE current_price=200, bidder=A

AS -> BC: broadcastBidUpdate(roomId=1,\n{type:BID, price:200, bidder:"张三", count:3, itemId:10})
BC -> SMT: convertAndSend("/topic/auction/1", msg)

== 消息推送到所有订阅者 ==
STOMP -> UA: {type:"BID", price:200, bidder:"张三", count:3}
STOMP -> UB: {type:"BID", price:200, bidder:"张三", count:3}
note over UA, UB: 两人同时收到，UI自动更新

== 被超越通知（点对点）==
AS -> BC: sendOutbidNotification("B",\n{type:OUTBID, newPrice:200, itemId:10})
BC -> SMT: convertAndSendToUser("B", "/queue/outbid", msg)
STOMP -> UB: {type:"OUTBID", newPrice:200}

@enduml
```

---

## 十六、前端 WebSocket 生命周期

```plantuml
@startuml
actor 用户 as User
participant "浏览器\n(SockJS + StompJS)" as Client
participant "Spring WebSocket\n/ws" as WS
participant "STOMP Broker\n/topic/auction/{roomId}" as Broker
participant "后端\nAuctionWsBroadcaster" as Backend

== 进入直播间 ==
User -> Client: 打开 /room/1
Client -> WS: new SockJS("/ws")
WS --> Client: 连接建立
Client -> WS: Stomp.over(sock)
Client -> WS: client.connect({})
WS --> Client: CONNECTED

== 订阅房间频道 ==
Client -> Broker: subscribe("/topic/auction/1")
Broker --> Client: 订阅成功

== 实时接收消息 ==
Backend -> Broker: 出价更新 / 竞拍事件
Broker -> Client: {type:"BID", price:200, bidder:"张三", count:3}
Client -> Client: 更新 currentPrice / currentBidderName / bidCount
Client -> Client: 更新右侧出价面板

Broker -> Client: {type:"EVENT", event:"DELAYED", newEndTime:"..."}
Client -> Client: 更新倒计时

== 离开直播间 ==
User -> Client: 关闭页面
Client -> WS: disconnect()
WS --> Client: 断开

== 断线重连 ==
Client -> Client: WebSocket 断开
Client -> WS: 3秒后自动重连
Client -> Broker: 重新订阅 "/topic/auction/1"

@enduml
```

---

## 十七、WebSocket vs REST 出价对比

```plantuml
@startuml
actor 用户 as User

== REST 出价（当前前端使用） ==
User -> User: 点出价按钮
User -> User: POST /api/auction/{id}/bid?amount=200
note right: HTTP 请求 → 后端处理 → 返回 JSON →\n通过 WebSocket 广播给所有人
User -> User: 等待 HTTP 响应 → 提示成功/失败

== WebSocket 出价（已配好，前端未用） ==
User -> User: 点出价按钮
User -> User: client.send("/app/bid", payload)
note right: WebSocket 通道 → 后端 @MessageMapping 接收 →\n处理结果通过 WebSocket 广播回来
User -> User: 收到广播消息 → 更新 UI

note over User
  两者效果完全一致：
  都调用同一个 placeBid() 方法
  都通过 AuctionWsBroadcaster 推送结果
  
  REST 方式更适合：
  - 需要明确知道出价成功/失败的 HTTP 状态码
  - 前端已有 axios 拦截器处理 401
  
  WebSocket 方式更适合：
  - 高并发场景下减少 HTTP 开销
  - 纯 WebSocket 通信，不混用 HTTP
@end note

@enduml
```

---

## 十八、Redis 分布式锁 —— 出价幂等性

```plantuml
@startuml
actor 用户 as User
participant "AuctionServiceImpl" as AS
participant "RedissonClient" as RC
participant "Redis" as Redis
database MySQL as DB

User -> AS: placeBid(10, 5, 200)
note right: 用户狂点出价按钮\nHTTP 请求 A 和请求 B 同时到达

== 请求 A ==
AS -> RC: getLock("lock:bid:10:5")
RC -> Redis: SET lock:bid:10:5 NX PX 3000
Redis --> RC: OK (获取锁成功)

AS -> AS: 5条规则校验
AS -> DB: UPDATE auction_items
AS -> DB: INSERT bids
AS -> Redis: ZADD auction:10:ranking user5 200
AS -> AS: WebSocket 广播
AS -> RC: unlock()
RC -> Redis: DEL lock:bid:10:5

== 请求 B（几乎同时） ==
AS -> RC: getLock("lock:bid:10:5")
RC -> Redis: SET lock:bid:10:5 NX PX 3000
Redis --> RC: nil (锁已被持有)
note right: tryLock() = false

AS -> AS: throw BizException\n(BID_LOCK_FAILED, "操作太频繁")
note right: 请求 B 被拒绝，不会重复扣款

User -> User: 收到 "操作太频繁，请稍后再试"

@enduml
```

---

## 十九、Redis Sorted Set —— 实时排行榜

```plantuml
@startuml
actor 用户 as User
participant "AuctionServiceImpl" as AS
participant "Redis" as Redis
participant "AuctionUserController" as UC
participant "前端 RoomDetail" as FE

== 1. 出价时写入排行榜 ==
User -> AS: placeBid(10, userId=5, amount=200)
AS -> Redis: ZADD auction:10:ranking user5 200
note right: Sorted Set 自动按 score(金额) 降序排列

== 2. 前端加载排行榜 ==
FE -> UC: GET /api/auction/10/ranking
UC -> Redis: ZREVRANGE auction:10:ranking 0 19 WITHSCORES
Redis --> UC: [{user5, 200}, {user3, 150}, {user7, 100}, ...]
UC -> UC: 组装 rank + userId + amount
UC --> FE: [{rank:1, amount:200}, {rank:2, amount:150}, ...]

== 3. 前端展示 ==
FE -> FE: 🥇 ¥200  🥈 ¥150  🥉 ¥100  #4 ¥80  #5 ¥50

== 4. 新出价自动刷新 ==
User -> AS: 另一个人出价 300
AS -> Redis: ZADD auction:10:ranking user9 300
note right: Sorted Set 自动重新排序
FE -> UC: 收到 WS BID 事件 → 调 ranking 接口刷新
UC -> Redis: ZREVRANGE ... 
Redis --> UC: [{user9, 300}, {user5, 200}, ...]

@enduml
```

---

## 二十、完整出价流程（含 Redis）

```plantuml
@startuml
actor 用户 as User
participant "AuctionServiceImpl" as AS
participant "RedissonClient" as RC
participant "Redis" as Redis
participant "AuctionWsBroadcaster" as BC
participant "BidMapper" as BM
database MySQL as DB
participant "STOMP" as Stomp

== 1. 分布式锁 ==
AS -> RC: getLock("lock:bid:10:5")
RC -> Redis: SET NX PX
Redis --> RC: OK → tryLock() = true

== 2. 规则校验 ==
AS -> AS: validateAuctionActive ✓
AS -> AS: validateIncrement ✓
AS -> AS: validateMaxPrice ✓
AS -> AS: validateBalance ✓

== 3. 计时 ==
AS -> AS: handleDelay() → 结束时延后

== 4. 落库 ==
AS -> DB: UPDATE auction_items\nSET current_price=200, bidder=5
AS -> BM: INSERT bids (item_id=10, user_id=5, amount=200)

== 5. Redis 排行榜 ==
AS -> Redis: ZADD auction:10:ranking user5 200

== 6. WebSocket 广播 ==
AS -> BC: broadcastBidUpdate(roomId, msg)
BC -> Stomp: /topic/auction/{roomId}
AS -> BC: sendOutbidNotification(oldBidder, msg)
BC -> Stomp: /user/oldBidder/queue/outbid

== 7. 封顶价判定 ==
AS -> AS: amount >= maxPrice? → endAuction()

== 8. 解锁 ==
AS -> RC: unlock()
RC -> Redis: DEL lock:bid:10:5

@enduml
```

---

## 二十一、主播修改直播间配置

```plantuml
@startuml
actor 主播 as Host
participant "LiveRoomController" as LRC
participant "LiveRoomService" as LRS
database MySQL as DB

Host -> LRC: PUT /api/admin/room/1?videoUrl=http://vjs.zencdn.net/v/oceans.mp4
note right: 可更新 title / coverImage / videoUrl / notice

LRC -> LRS: updateRoom(1, merchantId, null, null, videoUrl, null)

LRS -> DB: SELECT * FROM live_rooms WHERE id=1
DB --> LRS: room{merchantId:2}
LRS -> LRS: room.merchantId != merchantId ? → 403

LRS -> LRS: videoUrl != null → room.setVideoUrl(videoUrl)
note right: 只更新传入的非 null 字段

LRS -> DB: UPDATE live_rooms SET video_url=...
LRS --> LRC: ok
LRC --> Host: success

note over Host: 刷新用户端即可看到新视频

@enduml
```

---

## 接口汇总

### 主播端（需 token，role=1）

| 步骤 | 方法 | 路径 | 说明 |
|------|------|------|------|
| 创建直播间 | POST | `/api/admin/room` | `?title=&coverImage=&videoUrl=&notice=` |
| 修改直播间 | PUT | `/api/admin/room/{id}` | `?videoUrl=...` 可传任意字段组合 |
| 开播 | POST | `/api/admin/room/{id}/start` | status 1→2 |
| 发布竞拍 | POST | `/api/admin/auction` | body: {roomId, name, incrementAmount, ...} |
| 开始竞拍 | POST | `/api/admin/auction/{id}/start` | status 1→2, 记录 startTime |
| 取消竞拍 | POST | `/api/admin/auction/{id}/cancel` | `?reason=商品有问题` |
| 下播 | POST | `/api/admin/room/{id}/stop` | status 2→3 |

### 用户端（需 token）

| 步骤 | 方法 | 路径 | 说明 |
|------|------|------|------|
| 浏览直播中拍品 | GET | `/api/room/{roomId}/auctions` | 返回拍品列表 |
| 拍品详情 | GET | `/api/auction/{id}` | 含当前价/倒计时 |
| 出价 | POST | `/api/auction/{id}/bid` | `?amount=200` |
| 实时排行榜 | GET | `/api/auction/{id}/ranking` | Top 20，Redis Sorted Set |
| 出价记录 | GET | `/api/user/bids` | 我的出价历史 |
| 我的订单 | GET | `/api/user/orders` | 我买到的订单列表 |
| 支付 | POST | `/api/order/{id}/pay` | 模拟支付，扣余额 |

---

## WebSocket 广播消息参考

> 所有消息通过 STOMP 协议推送到 `/topic/auction/{roomId}`，房间内所有已连接 WebSocket 的客户端同时收到。

### 消息分类

| 消息类型 | `type` 字段 | 方向 | 触发时机 |
|---------|-----------|------|---------|
| 出价更新 | `BID` | 服务端 → 所有客户端 | 有人出价成功 |
| 竞拍事件 | `EVENT` | 服务端 → 所有客户端 | 状态变更（开始/结束/取消/延时） |
| 被超越 | `OUTBID` | 服务端 → 被超越的用户 | 出价被更高价覆盖 |
| 在线人数 | `ONLINE` | 服务端 → 房间内所有客户端 | 用户进/出房间 |

---

### 1. 出价更新消息 `type: "BID"`

**触发**：`AuctionServiceImpl.placeBid()` 第 202 行

```java
broadcaster.broadcastBidUpdate(item.getRoomId(),
    new BidUpdateMessage("BID", amount, bidderNick, item.getBidCount(), itemId));
```

**服务端代码**：
```java
// AuctionWsBroadcaster.java
public void broadcastBidUpdate(Long roomId, BidUpdateMessage msg) {
    messagingTemplate.convertAndSend("/topic/auction/" + roomId, msg);
}
```

**客户端收到的 JSON**：
```json
{
  "type": "BID",
  "price": 200.00,
  "bidder": "张三",
  "count": 5,
  "itemId": 10
}
```

**前端处理**（`RoomDetail/index.tsx`）：
```tsx
if (data.type === 'BID') {
    triggerFlash(data.itemId);  // 价格闪烁动画
    setItems(prev => prev.map(it =>
        it.id === data.itemId
            ? { ...it, currentPrice: data.price, currentBidderName: data.bidder, bidCount: data.count }
            : it
    ))
}
```

场上所有人都看到：当前价更新为 ¥200、出价者显示"张三"、出价次数变为 5。

---

### 2. 竞拍事件消息 `type: "EVENT"`

**触发**：`AuctionServiceImpl` 中状态变更方法末尾

| 事件 `event` | 触发位置 | 说明 |
|-------------|---------|------|
| `STARTED` | `startAuction()` 第 53 行 | 主播开始竞拍 |
| `SOLD` | `endAuction()` 第 73 行 | 竞拍成交（有人出价） |
| `ENDED` | `endAuction()` 第 73 行 | 竞拍结束（无人出价） |
| `CANCELLED` | `cancelAuction()` 第 62 行 | 主播取消竞拍 |
| `DELAYED` | `placeBid()` 第 205 行 | 结束前有人出价触发延时 |

**服务端代码**：
```java
// AuctionServiceImpl.java
private void broadcastAuctionEvent(AuctionItem item, String event) {
    AuctionEventMessage msg = new AuctionEventMessage();
    msg.setEvent(event);
    msg.setItemId(item.getId());
    // 只 DELAYED 事件带 newEndTime
    if (item.getActualEndTime() != null) {
        msg.setNewEndTime(item.getActualEndTime().toString());
    }
    // 只 SOLD 事件带 winner + finalPrice
    if (item.getStatus() == 4 && item.getWinnerId() != null) {
        msg.setWinner(getUserNick(item.getWinnerId()));
        msg.setFinalPrice(item.getCurrentPrice());
    }
    broadcaster.broadcastAuctionEvent(item.getRoomId(), msg);
}
```

**客户端收到的 JSON（示例：延时事件）**：
```json
{
  "type": "EVENT",
  "event": "DELAYED",
  "newEndTime": "2026-06-08T18:05:32",
  "itemId": 10,
  "winner": null,
  "finalPrice": null
}
```

**客户端收到的 JSON（示例：成交事件）**：
```json
{
  "type": "EVENT",
  "event": "SOLD",
  "newEndTime": null,
  "itemId": 10,
  "winner": "李四",
  "finalPrice": 1800.00
}
```

**前端处理**（`RoomDetail/index.tsx`）：
```tsx
if (data.type === 'EVENT') {
    if (data.event === 'SOLD')    message.success('🏆 竞拍成交！')
    if (data.event === 'ENDED')   message.info('竞拍已结束')
    if (data.event === 'CANCELLED') message.warning('竞拍已取消')
    if (data.event === 'DELAYED') message.info('🔥 有人出价，竞拍延时！')

    if (data.event === 'DELAYED' && data.newEndTime) {
        // 更新结束时间，倒计时自动重新计算
        setItems(prev => prev.map(it =>
            it.id === data.itemId ? { ...it, actualEndTime: data.newEndTime } : it
        ))
    } else if (data.event !== 'DELAYED' && data.event !== 'STARTED') {
        // 非延时/非开始 → 竞拍已结束，重新加载列表
        loadItems()
    }
}
```

---

### 3. 被超越通知 `type: "OUTBID"`（点对点）

**触发**：`AuctionServiceImpl.placeBid()` 第 208-210 行。当新出价覆盖了之前的最高出价，通知被超越的用户。

**服务端代码**：
```java
// 不推送到 /topic，而是 convertAndSendToUser —— 只推给被超越的那个用户
if (oldBidderId != null && !oldBidderId.equals(userId)) {
    broadcaster.sendOutbidNotification(String.valueOf(oldBidderId),
            new OutbidMessage("OUTBID", amount, itemId, item.getName()));
}
```

**推送方式**：
```java
// AuctionWsBroadcaster.java
public void sendOutbidNotification(String outbidUserId, OutbidMessage msg) {
    messagingTemplate.convertAndSendToUser(outbidUserId, "/queue/outbid", msg);
}
```

**客户端收到的 JSON**：
```json
{
  "type": "OUTBID",
  "newPrice": 200.00,
  "itemId": 10,
  "itemName": "翡翠手镯"
}
```

**前端订阅**（`RoomDetail/index.tsx`）：
```tsx
// 需要在前端订阅个人队列才能收到
client.subscribe('/user/queue/outbid', (msg) => {
    const data = JSON.parse(msg.body)
    message.warning(`你在『${data.itemName}』的出价被超越！新价格 ¥${data.newPrice}`)
})
```

---

### 4. 在线人数 `type: "ONLINE"`

**触发**：`WebSocketEventListener` 监听到用户订阅/断连房间 topic 时

**客户端收到的 JSON**：
```json
{
  "type": "ONLINE",
  "count": 8,
  "roomId": 1
}
```

**前端处理**：
```tsx
if (data.type === 'ONLINE') {
    setOnlineCount(data.count)
}
```

---

### 消息流向总图

```
主播 / 用户出价
     │
     ▼
AuctionServiceImpl.placeBid()
     │
     ├─ 分布式锁: Redisson RLock tryLock()
     ├─ 5 条规则校验
     ├─ 更新 MySQL（auction_items + bids）
     ├─ 更新 Redis Sorted Set（排行榜 ZADD）
     │
     ├─ broadcastBidUpdate()  ──→ /topic/auction/{roomId}  ──→ 所有人收到
     ├─ broadcastAuctionEvent() ──→ /topic/auction/{roomId}  ──→ 所有人收到(仅延时时)
     └─ sendOutbidNotification()──→ /user/{uid}/queue/outbid ──→ 被超越那一个人收到
```

### 房间隔离

- 房间 1 的用户订阅 `/topic/auction/1`，只收到房间 1 的消息
- 房间 2 的用户订阅 `/topic/auction/2`，只收到房间 2 的消息
- 不同房间互不干扰
