# 直播竞拍系统 - 数据库设计文档

## 一、ER 图

```
users ──1:1── live_rooms ──1:N── auction_items ──1:N── bids
  │                    │                     │
  │                    │                     └──1:1── orders
  │                    │
  └────────────────────┴──1:N── notifications
```

## 二、表设计

### 1. `users` 用户表

```sql
CREATE TABLE users (
    id              BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    username        VARCHAR(50)      NOT NULL UNIQUE,
    password_hash   VARCHAR(255)     NOT NULL,
    nickname        VARCHAR(50)      NOT NULL,
    avatar          VARCHAR(500)     DEFAULT '',
    role            TINYINT          NOT NULL DEFAULT 2 COMMENT '1:主播/商家, 2:普通用户',
    balance         DECIMAL(12,2)    NOT NULL DEFAULT 0.00 COMMENT '账户余额(模拟)',
    created_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';
```

**为什么设计这张表？**

用户是所有业务的主体——主播发布竞拍、用户参与出价、形成订单都依赖用户身份。把用户独立出来是系统的基础。

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `id` | BIGINT UNSIGNED 自增主键。竞拍系统用户量大，自增主键插入效率最高，且不会像 UUID 一样占用大量索引空间 |
| `username` / `password_hash` | 登录认证必须。`password_hash` 用 bcrypt 加密后存储，**绝不能存明文密码** |
| `nickname` | 前端展示用。出价时显示"张**"而非用户名，保护隐私。也用于排行榜和通知文案 |
| `avatar` | 排行版、出价列表展示头像，提升视觉体验 |
| `role` | **关键权限字段**。1=主播(商家)，2=普通用户。前端据此渲染不同页面，后端据此做权限控制。用 TINYINT 而非 ENUM，更灵活 |
| `balance` | 模拟支付场景。用户出价时冻结余额，成交后扣款，失败后解冻 |
| `created_at/updated_at` | 标准审计字段 |

---

### 2. `live_rooms` 直播间表

```sql
CREATE TABLE live_rooms (
    id              BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    merchant_id     BIGINT UNSIGNED  NOT NULL UNIQUE,
    title           VARCHAR(100)     NOT NULL COMMENT '直播间标题',
    cover_image     VARCHAR(500)     DEFAULT '' COMMENT '封面图',
    status          TINYINT          NOT NULL DEFAULT 1 COMMENT '1:未开播, 2:直播中, 3:已结束',
    video_url       VARCHAR(500)     DEFAULT '' COMMENT '模拟直播视频地址',
    notice          VARCHAR(500)     DEFAULT '' COMMENT '直播间公告',
    created_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (merchant_id) REFERENCES users(id),
    INDEX idx_merchant (merchant_id),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='直播间表';
```

**为什么设计这张表？**

竞拍发生在直播间里。一个主播只有一个直播间，每个直播间可以上架多个拍品。直播间是所有竞拍活动的"容器"，同时也是 WebSocket 房间隔离的天然单位——每个直播间对应一个 WS 房间名（如 `room:101`），房间内用户只收到本房间的竞拍消息。

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `merchant_id` | 一对一关系，UNIQUE 约束保证一个账号只有一个直播间。查"我的直播间"用此字段 |
| `title` | 直播间名称，如"老王翡翠专场"，前端页面标题展示 |
| `cover_image` | 直播间封面图，在直播间列表页展示，吸引用户点击 |
| `status` | **状态机字段**。1(未开播) → 2(直播中) → 3(已结束)。已结束的直播间不能再上架拍品 |
| `video_url` | 赛题允许用固定视频源模拟直播画面，存在数据库方便更换 |
| `notice` | 直播间顶部公告，如"今晚8点拍卖翡翠手镯，不见不散！" |
| `idx_merchant` | 查某主播的所有直播间 |
| `idx_status` | 查所有"直播中"的直播间，首页展示用 |

---

### 3. `auction_items` 竞拍商品表（核心表）

```sql
CREATE TABLE auction_items (
    id                  BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    room_id             BIGINT UNSIGNED  NOT NULL,
    merchant_id         BIGINT UNSIGNED  NOT NULL,
    name                VARCHAR(200)     NOT NULL COMMENT '商品名称',
    description         TEXT             COMMENT '商品描述',
    images              JSON             COMMENT '商品图片列表 ["url1","url2"]',
    -- 竞拍规则（内联，不拆表）
    start_price         DECIMAL(12,2)    NOT NULL DEFAULT 0.00 COMMENT '起拍价',
    increment_amount    DECIMAL(12,2)    NOT NULL COMMENT '加价幅度(步长)',
    max_price           DECIMAL(12,2)    DEFAULT NULL COMMENT '封顶价(NULL=不设上限)',
    duration_minutes    INT              NOT NULL COMMENT '竞拍时长(分钟)',
    delay_seconds       INT              NOT NULL DEFAULT 10 COMMENT '延时秒数(10-30)',
    -- 运行时状态（高频读写，冗余避免聚合查询）
    current_price       DECIMAL(12,2)    NOT NULL DEFAULT 0.00 COMMENT '当前最高出价',
    current_bidder_id   BIGINT UNSIGNED  DEFAULT NULL COMMENT '当前最高出价者',
    bid_count           INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '总出价次数(去重后有效出价)',
    -- 时间线
    start_time          DATETIME         DEFAULT NULL COMMENT '竞拍开始时间',
    planned_end_time    DATETIME         DEFAULT NULL COMMENT '计划结束时间',
    actual_end_time     DATETIME         DEFAULT NULL COMMENT '实际结束时间(延时后)',
    -- 状态机
    status              TINYINT          NOT NULL DEFAULT 1 COMMENT '1:待开始, 2:竞拍中, 3:已结束(流拍), 4:已成交, 5:已取消',
    winner_id           BIGINT UNSIGNED  DEFAULT NULL COMMENT '最终得主',
    cancel_reason       VARCHAR(500)     DEFAULT NULL COMMENT '取消原因',
    created_at          DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (room_id) REFERENCES live_rooms(id),
    FOREIGN KEY (merchant_id) REFERENCES users(id),
    INDEX idx_room (room_id),
    INDEX idx_merchant (merchant_id),
    INDEX idx_status (status),
    INDEX idx_room_status (room_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='竞拍商品表(含规则)';
```

**为什么设计这张表？**

这是整个系统的核心。每个竞拍商品有独立的规则配置和运行时状态。

**为什么竞拍规则不单独拆表？**
一个商品只对应一套规则（起拍价、加价幅度、封顶价、延时），规则字段不多。内联在主表里：
- 查询时不需要 JOIN，一次查询拿全数据
- 插入商品时一个 INSERT 就把规则一起写入
- 拆表反而增加了复杂度和查询开销

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `images` (JSON) | 一个商品可能有多张图。MySQL 5.7+ 原生支持 JSON，比逗号分割字符串规范，比独立的 images 子表查询简单。前端直接 `JSON.parse()` 拿到数组 |
| `start_price` | 赛题说"0元起拍"，但实际运营中可能改成 100 元起拍。存为变量而非写死，给未来留扩展空间 |
| `increment_amount` | **加价幅度规则的核心变量**。后端校验每笔出价时必须检查：`新出价 - 当前价 ≥ increment_amount` |
| `max_price` (NULL) | **封顶价**。NULL 表示不设上限。当 `current_price >= max_price` 时，竞拍自动结束并成交。设置 NULL 而非 9999999，语义更清晰 |
| `duration_minutes` | 竞拍时长。`planned_end_time = start_time + duration_minutes` |
| `delay_seconds` | **自动延时规则的核心变量**。赛题要求此值在 10-30 秒之间。结束前 N 秒内有人出价，`actual_end_time` 向后推 `delay_seconds` 秒 |
| `current_price` / `current_bidder_id` | **高频读写冗余字段，这是性能优化关键决策**。每次出价都更新这两个字段。如果每次展示"当前最高出价"都去 bids 表做 `SELECT MAX(bid_amount)`，在 100+ 并发出价下会成为性能瓶颈。冗余到主表，一条 SELECT 拿到所有展示信息 |
| `bid_count` | 前端展示"已有 18 人出价"。同样是冗余字段，避免 COUNT(DISTINCT user_id) |
| `planned_end_time` vs `actual_end_time` | 两个时间各有用途：`planned_end_time` 是原始截止时间，`actual_end_time` 会因延时不断推后。前端判断"是否进入了延时阶段"用的是 `actual_end_time > planned_end_time` |
| `status` (5种状态) | **状态机核心**。操作前必须校验当前状态是否允许：待开始→竞拍中→已成交/已结束/已取消 |
| `winner_id` | 标记最终得主。竞拍结束时从 `current_bidder_id` 复制过来并固化 |
| `cancel_reason` | 主播取消竞拍时记录原因（赛题明确提到"异常取消"），方便审计 |
| `idx_room_status` | **最频繁的复合查询**：某直播间下所有"竞拍中"的拍品。复合索引完全覆盖，无需回表 |
| `idx_room` + `idx_merchant` | 分别支持"直播间下的所有拍品"和"我发布的拍品"查询 |

**状态机流转图**：
```
待开始(1) ──[启动竞拍]──→ 竞拍中(2)
                              │
              ┌───────────────┼───────────────┐
              ↓               ↓               ↓
         已成交(4)      已结束/流拍(3)    已取消(5)
```
---

### 4. `bids` 出价记录表

```sql
CREATE TABLE bids (
    id              BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    item_id         BIGINT UNSIGNED  NOT NULL,
    user_id         BIGINT UNSIGNED  NOT NULL,
    bid_amount      DECIMAL(12,2)    NOT NULL COMMENT '出价金额(严格模式: 起拍价+N×步长)',
    bid_time        DATETIME(3)      NOT NULL COMMENT '出价时间(毫秒精度)',
    is_valid        TINYINT          NOT NULL DEFAULT 1 COMMENT '1:有效, 0:被超越',
    client_ip       VARCHAR(45)      DEFAULT NULL COMMENT '客户端IP(防刷)',
    created_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (item_id) REFERENCES auction_items(id),
    FOREIGN KEY (user_id) REFERENCES users(id),
    INDEX idx_item (item_id),
    INDEX idx_item_user (item_id, user_id),
    INDEX idx_item_time (item_id, bid_time DESC),
    INDEX idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='出价记录表';
```

**为什么设计这张表？**

出价是竞拍系统**最高频的写入操作**。必须独立成表：

1. **审计要求** — 所有出价历史都需要可追溯
2. **排名计算数据源** — 实时排行榜从这张表计算
3. **用户出价历史** — "我的出价记录"功能依赖此表
4. **数据库与缓存分工** — 竞拍进行中，实时数据在 Redis 处理；竞拍结束后，完整历史持久化在 MySQL

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `bid_time` (DATETIME(3)) | **毫秒精度，这是赛题"毫秒级实时同步"的数据库基础**。两笔出价若发生在同一秒，谁先谁后必须靠毫秒判断。MySQL 的 DATETIME(3) 支持毫秒级精度，比 TIMESTAMP 更精确 |
| `bid_amount` | 存实际出价金额。严格模式下，出价 = `start_price + N × increment_amount`（N 为正整数），后端代码负责校验，字段不设额外约束以保持灵活性 |
| `is_valid` | **关键设计决策**。一笔出价被后来的出价超越后，不删除记录，而是标记为无效。好处：①保留完整出价历史 ②方便计算有效参与人数 ③审计追查不会被超越的出价 |
| `client_ip` | 防刷辅助。配合 Redis 做 IP 维度的出价频率限制，防止脚本恶意刷单 |
| `idx_item_user` | 高频查询：某用户在某拍品上出过几次价。"我的出价记录"展示页的查询 |
| `idx_item_time` | 最核心查询：按时间倒序看某拍品的出价流水。前端实时出价列表依赖此索引 |
| `idx_user` | 用户全部出价历史（跨拍品） |

---

### 5. `orders` 订单表

```sql
CREATE TABLE orders (
    id              BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    item_id         BIGINT UNSIGNED  NOT NULL,
    buyer_id        BIGINT UNSIGNED  NOT NULL COMMENT '买家(竞拍得主)',
    seller_id       BIGINT UNSIGNED  NOT NULL COMMENT '卖家(主播/商家)',
    final_price     DECIMAL(12,2)    NOT NULL COMMENT '成交价',
    status          TINYINT          NOT NULL DEFAULT 1 COMMENT '1:待付款, 2:已付款, 3:已取消',
    paid_at         DATETIME         DEFAULT NULL COMMENT '付款时间',
    created_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (item_id) REFERENCES auction_items(id),
    FOREIGN KEY (buyer_id) REFERENCES users(id),
    FOREIGN KEY (seller_id) REFERENCES users(id),
    INDEX idx_buyer (buyer_id),
    INDEX idx_seller (seller_id),
    INDEX idx_item (item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';
```

**为什么设计这张表？**

赛题明确要求"成交后自动生成订单"，这是竞拍业务闭环的最后一步。把"竞拍活动"转化为"交易记录"。

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `final_price` | 不是 `auction_items.current_price` 的简单引用，而是**显式固化一份**。订单一旦生成，价格就固化了。即使未来拍品数据被归档清理，订单依然可以独立追溯 |
| `status` | 模拟支付流程。待付款→已付款→已取消。前端做一个简单的支付确认页，展示订单状态流转 |
| `buyer_id` / `seller_id` | 订单关联买卖双方。后续可以做"我买到的"和"我卖出的"两个列表 |
| `paid_at` | 记录实际付款时间。如果用户超时未付款（比如 15 分钟），后台可以自动取消订单 |
| `created_at` | 等同于拍卖成交时间，方便按时间维度统计 |

---

### 6. `notifications` 通知表

```sql
CREATE TABLE notifications (
    id              BIGINT UNSIGNED  AUTO_INCREMENT PRIMARY KEY,
    user_id         BIGINT UNSIGNED  NOT NULL,
    item_id         BIGINT UNSIGNED  NOT NULL,
    type            TINYINT          NOT NULL COMMENT '1:被超越, 2:竞拍延时, 3:竞拍结束, 4:竞拍获胜, 5:商品上架提醒',
    content         VARCHAR(500)     NOT NULL COMMENT '通知内容',
    is_read         TINYINT          NOT NULL DEFAULT 0 COMMENT '0:未读, 1:已读',
    created_at      DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (user_id) REFERENCES users(id),
    FOREIGN KEY (item_id) REFERENCES auction_items(id),
    INDEX idx_user_read (user_id, is_read, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通知记录表';
```

**为什么设计这张表？**

赛题要求的关键提醒（"被超越"、"竞拍延时"、"竞拍结束"、"获胜"）不能只靠 WebSocket 实时推送——用户可能不在线，WebSocket 消息就丢失了。

| 字段 | 为什么设计这个字段 |
|------|-------------------|
| `type` | 枚举通知类型。前端根据 type 渲染不同的图标和跳转行为。虽然 WebSocket 也能通过事件类型区分，但持久化通知必须有一个明确的类型标识 |
| `content` | 冗余存一段已渲染好的文案。例如"您在『翡翠手镯』的竞拍中被超越了！当前最高价 ¥1,200"。前端直接展示，后端拼接好文案 |
| `is_read` | 做红点未读提示的标记。结合 `created_at` 倒序，拉未读列表 |
| `idx_user_read` | 核心查询：某用户的未读通知列表。复合索引完全覆盖此查询 |
| `item_id` | 点击通知跳转到具体拍品详情页时用 |

---

## 三、核心设计原则总结

1. **规则内联不拆表** — 一个商品一套规则，字段少，内联在主表减少 JOIN
2. **冗余字段换读性能** — `current_price`、`current_bidder_id`、`bid_count` 冗余到主表，避免每次展示都去 bids 表做聚合
3. **状态机用 TINYINT 枚举** — 比 ENUM 类型更可控，比字符串更省空间
4. **出价用 `is_valid` 标记而非物理删除** — 保留完整历史，可审计可追溯
5. **DATETIME(3) 毫秒精度** — 竞拍出价时序判断的基础保障
6. **MySQL 持久化 + Redis 高频读写** — 各司其职，缓存层异步批量落库

## 四、Redis 辅助数据结构

MySQL 负责持久化，Redis 负责竞拍进行中的高频读写：

| Key | 类型 | 用途 |
|-----|------|------|
| `auction:{id}:price` | String | 当前最高出价 |
| `auction:{id}:bidder` | String | 当前最高出价者ID |
| `auction:{id}:ranking` | Sorted Set | 实时排行榜(member=userId, score=出价额) |
| `auction:{id}:bidders` | Set | 参与人数统计 |
| `auction:{id}:end_time` | String | 实际结束时间戳 |
| `lock:bid:{id}:{uid}` | String(NX+PX) | 出价分布式锁(幂等性) |
| `room:{id}:online` | Set | 直播间在线用户 |
| `rate:{uid}:bid` | String(INCR) | 出价频率限制 |
