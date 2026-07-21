# 直播竞拍系统 - 后端技术选型文档

## 一、选型总览

| 层 | 技术选型 | 版本 |
|----|------|----|
| 基础框架 | Spring Boot | 2.7.18 |
| JDK | Java | 17 LTS |
| 构建工具 | Maven | 3.8+ |
| ORM | MyBatis-Plus | 3.5.5 |
| WebSocket | Spring WebSocket + STOMP | — |
| 关系数据库 | MySQL | 8.0 |
| 缓存/分布式锁 | Redis + Redisson | 7.x / 3.23.x |
| 连接池 | HikariCP | Spring Boot 默认 |
| JSON | Jackson | Spring Boot 默认 |
| API 文档 | Knife4j (Swagger) | 4.3.x |
| 工具类 | Hutool | 5.8.x |
| 日志 | Logback (SLF4J) | Spring Boot 默认 |

---

## 二、各技术详细分析

### 2.1 基础框架：Spring Boot 2.7.18

**为什么选它？**

- Spring Boot 是 Java 后端的事实标准，Spring 生态无缝集成
- 2.7.18 是 2.x 最终版，功能稳定，社区资料最多
- 内嵌 Tomcat，一行 `main` 启动，无需外部部署

**对比 Spring MVC**

| Spring Boot | 传统 Spring MVC |
|:---|:---|
| starter 一行引入，自动配置 | 需要手写大量 XML 或配置类 |
| 内嵌 Tomcat，直接 `main` 启动 | 需要额外部署 WAR 到 Tomcat |
| actuator 开箱即用监控 | 需要自行集成 |
| 缺点：自动配置有隐式行为，偶尔需要排除 | 优点：完全可控，轻量 |

**竞拍场景的适配点**

- `@Scheduled` 注解 -> 竞拍倒计时轮询
- `@Transactional` -> 出价扣款的事务控制
- actuator health endpoint -> 监听 Redis/MySQL 健康状态

---

### 2.2 JDK 版本：Java 17 LTS

**为什么选 JDK 17？**

| 原因 | 说明 |
|------|------|
| LTS 长期支持 | Oracle 支持到 2029 年，不会短期过期 |
| Record 类 | DTO 一行写完，告别 getter/setter 模板 |
| Pattern Matching | switch 表达式更简洁，降低 if-else 嵌套 |
| Spring Boot 2.7 最佳适配 | 官方推荐版本，坑最少 |
| GC 优化 | G1 GC 从 JDK 11 后持续改进，高并发场景更稳 |

**对比 JDK 8 / JDK 21**

| JDK 8 | JDK 17（选这个） | JDK 21 |
|-------|:---:|-------|
| 资料最多 | 成熟 | 最新 LTS |
| 无 Record、无 Sealed | Record 一行搞定 POJO | 虚拟线程（协程） |
| 无现代 switch | switch 模式匹配 | 生态还在追赶 |
| Win: 资料最多 | Win: **平衡成熟与新特性** | Win: 未来趋势 |

```java
// JDK 17 - Record 替代传统 DTO
// 以前 30 行 getter/setter，现在 1 行
public record BidRequest(Long itemId, BigDecimal amount) {}

// JDK 17 - switch 模式匹配
switch (status) {
    case PENDING -> throw new BizException("竞拍尚未开始");
    case ACTIVE  -> processBid(item, user, amount);
    case ENDED   -> throw new BizException("竞拍已结束");
}
```

---

### 2.3 构建工具：Maven 3.8+

**为什么选 Maven？**

- XML 配置直观，团队成员无需学习 Groovy DSL
- `dependencyManagement` 依赖版本统一管理，冲突解决机制成熟
- 国内镜像源（阿里云）覆盖完整，下载速度快
- Spring Boot 官方文档以 Maven 为主示例

**对比 Gradle**

| Maven | Gradle |
|:---|:---|
| XML 配置，IDE 支持 100% | Groovy/Kotlin DSL，IDE 偶尔报红 |
| 依赖管理（dependencyManagement）成熟 | 依赖解析约束不如 Maven 直观 |
| 构建速度较慢，无缓存增量 | 增量构建快，有 Daemon 缓存 |
| Win: **稳定、坑少、团队熟悉** | Win: 快，适合大型多模块项目 |

**多模块设计**

```
dy-live-auction/
├── pom.xml                 (父 POM)
├── dy-common/              (公共模块：工具类、统一返回体、异常定义)
├── dy-dao/                 (持久层：实体、Mapper、数据库配置)
├── dy-service/             (业务层：竞拍逻辑、状态机、出价校验)
└── dy-api/                 (接口层：Controller、WebSocket、启动类)
```

分层原因：
- **dy-common** 被其他模块共同依赖，避免循环引用
- **dy-dao** 隔离 SQL，纯数据访问
- **dy-service** 竞拍核心逻辑，可独立测试
- **dy-api** 对外暴露接口，处理请求/响应

---

### 2.4 ORM：MyBatis-Plus 3.5.5

**为什么选 MyBatis-Plus？**

1. **竞拍出价是高并发点写入**，需要精确控制 SQL
2. 现有的 6 张表建表 SQL 直接可用，不需要从实体反推表结构
3. Lambda 条件构造器灵活，复杂查询不用拼字符串
4. 分页插件 + 乐观锁插件开箱即用

**对比 Spring Data JPA**

| MyBatis-Plus | JPA (Hibernate) |
|:---|:---|
| SQL 完全可控，手写精确 | SQL 自动生成，不可控（自动 flush 意外写库） |
| 出价写入：自己写 `UPDATE SET current_price = ?` | 报错难排查，N+1 查询隐性问题 |
| Lambda 条件构造器，类型安全 | Criteria API/JPQL，学习成本高 |
| 学习曲线低，接近 JDBC | 需理解 Session、L1/L2 缓存、Flush 时机 |
| Win: **高并发写入场景更安全** | Win: 单表 CRUD 零代码 |

**竞拍场景核心用法**

```java
// 1. Lambda 条件构造器 - 查询某直播间竞拍中的商品
List<AuctionItem> items = auctionItemMapper.selectList(
    new LambdaQueryWrapper<AuctionItem>()
        .eq(AuctionItem::getRoomId, roomId)
        .eq(AuctionItem::getStatus, 2)  // 竞拍中
);

// 2. 乐观更新 - 出价 UPDATE，防并发覆盖
UpdateWrapper<AuctionItem> uw = new UpdateWrapper<>();
uw.setSql("current_price = " + newPrice)
  .setSql("current_bidder_id = " + userId)
  .setSql("bid_count = bid_count + 1")
  .eq("id", itemId)
  .eq("current_price", oldPrice);  // 乐观锁：CAS 更新
```

---

### 2.5 WebSocket：Spring WebSocket + STOMP

**为什么选 Spring WebSocket？**

- Spring 内建，不需要额外引入 Netty 的 JAR 和复杂配置
- STOMP 协议提供 pub/sub 模型，天然适配"直播间 = 房间"的场景
- 与 Spring Security/Interceptor 深度集成，权限控制好做
- Tomcat NIO 轻松支撑千级并发长连接

**对比 Netty**

| Spring WebSocket | Netty |
|:---|:---|
| 5 分钟配好，开箱即用 | 学习曲线陡，EventLoop/Pipeline 概念多 |
| 千级并发绰绰有余（赛题要求 100+） | 万级并发方案（但赛题用不上） |
| Spring 集成零成本 | 需手动桥接 Spring 容器 |
| 内置 STOMP pub/sub | 需自己实现 pub/sub 或引入额外库 |
| Win: **开发效率、交付速度** | Win: 极致性能（10000+ 连接） |

**直播间隔离方案**

```java
// 房间级路由：每个直播间一个 STOMP topic
@MessageMapping("/bid/{roomId}")
@SendTo("/topic/auction/{roomId}")  // 只有房间内的用户收到
public BidResult placeBid(@DestinationVariable Long roomId, BidRequest request) {
    // ...
}
```

---

### 2.6 数据库连接：MySQL 8.0 + HikariCP

**为什么选 MySQL 8.0？**

- MySQL 在竞拍/电商场景的落地案例最多
- JSON 类型原生支持（商品多图存储）
- CTE（WITH 子句）和窗口函数方便复杂排行统计
- 你的建表 SQL 已基于 MySQL 8.0 语法编写

**为什么用 HikariCP 连接池？**

Spring Boot 2.x 默认连接池，零配置启用。

| HikariCP | Druid |
|:---|:---|
| Spring Boot 默认，零配置 | 需自己追加依赖和配置 |
| 最快连接池（字节码级优化） | SQL 监控面板强大 |
| 够用 | 更全面但更重 |
| Win: **开箱即用，极致性能** | Win: 可视化监控，适合运维场景 |

---

### 2.7 缓存与分布式锁：Redis + Redisson

**为什么用 Redis？**

- 竞拍进行中，出价、排名、倒计时这些都是高频读写（每秒数十次）
- MySQL 扛不住这种频次 -> Redis 写，异步批量落 MySQL
- Sorted Set -> 实时排行榜，O(logN) 复杂度的 ZREVRANGE
- SET NX PX -> 出价分布式锁，防重复扣款

**为什么选 Redisson 而非 Spring Data Redis？**

| Redisson | Spring Data Redis |
|:---|:---|
| 分布式锁：`RLock` 一行代码搞定，自动看门狗续期 | 需手动用 `setIfAbsent + expire`，容易写出 bug |
| 分布式信号量/计数器等高级数据结构 | 只有基础的 Value/Hash/Set/ZSet 模板 |
| 支持 Redis Cluster/哨兵模式 | 需额外配置 |
| 文档全是 Java API 示例 | 基于 Redis Template，模板式操作 |
| Win: **分布式锁是竞拍核心依赖**，Redisson 是教科书方案 | Win: 和 Spring 耦合更紧密 |

```java
// 分布式锁 - 出价幂等性
RLock lock = redissonClient.getLock("lock:bid:" + itemId + ":" + userId);
if (lock.tryLock(0, 5, TimeUnit.SECONDS)) {
    try {
        // 出价逻辑
    } finally {
        lock.unlock();
    }
}
```

---

### 2.8 其他组件

**Knife4j (Swagger) — API 文档**

| Knife4j | SpringDoc OpenAPI |
|:---|:---|
| 国产，界面友好 | 官方标准 |
| 离线文档导出方便 | — |
| Win: **国内团队用得最多，资料全** | — |

**Hutool — 工具类库**

Java 开发中高频重复代码（日期、加密、HTTP、UUID）的集合。
- `SecureUtil.md5()` -> 密码加密
- `DateUtil.offsetMinute()` -> 竞拍结束时间计算
- `IdUtil.simpleUUID()` -> 业务 ID 生成

**Jackson — JSON 序列化**

Spring Boot 默认，不需要额外引入 fastjson/Gson。

---

## 三、架构分层

```
┌─────────────────────────────────────────────┐
│  dy-api (Controller + WebSocket)            │
│  @RestController + @MessageMapping          │
├─────────────────────────────────────────────┤
│  dy-service (业务逻辑)                       │
│  竞拍状态机 / 出价校验 / 延时逻辑 / 订单生成    │
├─────────────────────────────────────────────┤
│  dy-dao (数据访问)                           │
│  MyBatis-Plus Mapper + Entity               │
├──────────────┬──────────────────────────────┤
│  MySQL 8.0   │  Redis + Redisson            │
│  持久化存储    │  缓存 / 排行 / 锁 / 在线状态    │
└──────────────┴──────────────────────────────┘
         共享层: dy-common (工具 / 异常 / 统一返回体)
```

## 四、未选择的技术及原因

| 未选技术 | 为什么不用 |
|---------|-----------|
| Spring Cloud Gateway | 单体应用不需要网关 |
| Spring Security | 赛题不要求复杂权限，简单的 JWT Filter 过滤即可 |
| Seata 分布式事务 | 单体架构，不需要分布式事务 |
| RocketMQ / Kafka | 竞拍实时性是毫秒级，消息队列有延迟，WS 直接推更合适 |
| Elasticsearch | 全文检索不是赛题需求，MySQL LIKE 够用 |
| Docker | 开发阶段先不引入，部署段再考虑 |
| Spring Cloud Alibaba | NACOS/Sentinel 都是微服务组件，单体不需要 |
