# 直播竞拍系统 - 后端框架设计文档

## 一、目录结构

```
server/
├── pom.xml                              # 父 POM：统一版本管理
├── dy-common/                           # 公共模块（不依赖任何业务模块）
│   ├── pom.xml
│   └── src/main/java/com/dy/liveauction/common/
│       ├── result/
│       │   ├── Result.java              # 统一返回体 {code, message, data}
│       │   └── PageResult.java          # 分页返回体
│       ├── exception/
│       │   ├── BizException.java        # 业务异常（service 层抛出）
│       │   └── ErrorCode.java           # 错误码枚举（所有已知错误统一管理）
│       ├── enums/
│       │   ├── AuctionStatus.java       # 竞拍状态枚举
│       │   ├── LiveRoomStatus.java      # 直播间状态枚举
│       │   ├── UserRole.java            # 用户角色枚举
│       │   ├── OrderStatus.java         # 订单状态枚举
│       │   └── NotificationType.java    # 通知类型枚举
│       └── base/
│           └── BaseEntity.java          # 实体基类（约定字段，不引入ORM依赖）
│
├── dy-dao/                              # 持久层
│   ├── pom.xml
│   └── src/main/java/com/dy/liveauction/dao/
│       ├── config/
│       │   └── MybatisPlusConfig.java   # 分页插件 + 自动填充
│       ├── entity/                      # 实体类（6张表，见 database-design.md）
│       │   ├── User.java
│       │   ├── LiveRoom.java
│       │   ├── AuctionItem.java
│       │   ├── Bid.java
│       │   ├── Order.java
│       │   └── Notification.java
│       └── mapper/                      # Mapper 接口（继承 BaseMapper 即拥有 CRUD）
│           └── ...Mapper.java (×6)
│
├── dy-service/                          # 业务层
│   ├── pom.xml
│   └── src/main/java/com/dy/liveauction/service/
│       ├── auction/
│       │   └── AuctionService.java      # 竞拍服务接口
│       ├── bid/                         # 出价服务（待实现）
│       ├── order/                       # 订单服务（待实现）
│       ├── websocket/                   # WebSocket 推送管理（待实现）
│       └── event/
│           └── AuctionStatusChangeEvent.java  # 竞拍事件（Spring 事件机制）
│
└── dy-api/                              # 接口层（启动模块）
    ├── pom.xml
    └── src/main/java/com/dy/liveauction/
        ├── DyLiveAuctionApplication.java   # 启动类
        ├── api/
        │   ├── config/
        │   │   ├── RedisConfig.java        # Redis 序列化
        │   │   ├── WebSocketConfig.java    # STOMP + 房间隔离
        │   │   └── Knife4jConfig.java      # API 文档
        │   ├── controller/
        │   │   └── HealthController.java   # 健康检查
        │   └── handler/
        │       └── GlobalExceptionHandler.java  # 全局异常兜底
        └── resources/
            └── application.yml
```

---

## 二、分层职责与依赖关系

```
dy-api
  ↓ 依赖
dy-service
  ↓ 依赖
dy-dao
  ↓ 依赖
dy-common
```

| 模块 | 职责 | 可依赖 |
|------|------|-------|
| **dy-common** | 全项目共享：返回体、异常、枚举、基类 | 无（仅第三方库） |
| **dy-dao** | 数据访问：实体映射、SQL、数据库配置 | dy-common |
| **dy-service** | 业务逻辑：竞拍规则、状态机、出价校验、订单 | dy-dao |
| **dy-api** | 对外接口：REST Controller、WebSocket、全局配置 | dy-service |

**为什么这样分层？**
- 每个模块职责单一，修改一层不影响其他层
- 循环依赖被单向的依赖链杜绝
- 新成员看目录结构就能理解代码组织

---

## 三、核心扩展点

### 3.1 新增错误码

在 `ErrorCode.java` 中加一行：

```java
BID_RATE_LIMIT(2009, "出价过于频繁，请稍后再试"),
```

`GlobalExceptionHandler` 会自动捕获 `BizException(ErrorCode.BID_RATE_LIMIT)` 并返回统一格式，无需额外配置。

### 3.2 新增实体

1. 在 `dy-dao/entity/` 新建实体类，继承 `BaseEntity`
2. 用 `@TableName("表名")` 注解类，字段自动映射
3. 在 `dy-dao/mapper/` 新建 `XxxMapper extends BaseMapper<Xxx>`
4. 完成——BaseMapper 自带 CRUD，无需写 XML

### 3.3 新增业务接口

1. 在 `dy-service/` 下新建子包和接口
2. 在同模块写实现类
3. 利用 Spring `@EventListener` 监听 `AuctionStatusChangeEvent`——监听者对核心竞拍逻辑零侵入

例如：当竞拍结束时，订单服务、通知服务、日志服务各自监听：

```java
@EventListener
public void onAuctionEnd(AuctionStatusChangeEvent event) {
    if (event.getNewStatus() == AuctionStatus.SOLD.getCode()) {
        // 生成订单
        orderService.createOrder(event.getItemId(), event.getWinnerId());
    }
}
```

### 3.4 新增 API 接口

在 `dy-api/controller/` 新建 Controller。所有 Controller 返回 `Result<T>` 即可获得统一格式。API 文档由 Knife4j 自动生成，访问 `http://localhost:8080/doc.html`。

### 3.5 新增竞拍规则

修改 `AuctionService` 实现类中的出价校验逻辑即可。5 条规则分散在独立方法中，每条的修改互不影响：

```java
private void validateIncrement(BigDecimal currentPrice, BigDecimal bidAmount, BigDecimal increment) {
    // 规则：bidAmount >= currentPrice + increment
}
private void validateMaxPrice(BigDecimal bidAmount, BigDecimal maxPrice) {
    // 规则：达到封顶价自动成交
}
```

---

## 四、关键设计模式

| 模式 | 应用位置 | 解决什么问题 |
|------|---------|-------------|
| **分层架构** | 4 模块拆分 | 修改数据层不影响接口层 |
| **模板方法** | BaseEntity / BaseMapper | 实体和 Mapper 不用写样板代码 |
| **观察者模式** | AuctionStatusChangeEvent + @EventListener | 竞拍状态变更后，订单/通知/日志模块自动响应，零耦合 |
| **策略模式** | AuctionService 接口 + 实现类 | 未来切换竞拍玩法（英式/荷兰式）只需换实现类 |
| **全局异常** | GlobalExceptionHandler | 所有异常统一捕获，前端只解析一种返回格式 |

---

## 五、启动验证

```bash
# 1. 初始化数据库
mysql -u root -p < docs/init.sql

# 2. 启动 Redis
redis-server

# 3. 启动项目
cd server
mvn clean compile -DskipTests    # 先编译检查
mvn spring-boot:run               # 启动（工作目录必须在 server/）
```

验证成功：
- `curl http://localhost:8080/api/health` 返回 `{"code":200,"message":"success","data":"ok"}`
- `http://localhost:8080/doc.html` 可查看 API 文档

---

## 六、依赖版本一览

| 组件 | 版本 | 用途 |
|------|------|------|
| Spring Boot | 2.7.18 | 基础框架 |
| JDK | 17 LTS | 运行环境 |
| MyBatis-Plus | 3.5.5 | ORM |
| MySQL | 8.0.33 | 持久化数据库 |
| Redisson | 3.23.5 | Redis 客户端 + 分布式锁 |
| Knife4j | 4.3.0 | API 文档 |
| Hutool | 5.8.28 | 工具集 |
| Lombok | — | 减少样板代码 |
