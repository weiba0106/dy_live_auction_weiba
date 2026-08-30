# 直播竞拍全栈系统（dy_live_auction）

一个面向直播场景的实时竞拍系统：主播创建直播间和拍品，买家报名并冻结保证金，竞拍请求由 Redis Lua 原子裁决，结果通过 RabbitMQ 异步落库，并通过 STOMP/WebSocket 推送实时状态。

## 1. 功能概览

- 主播端：直播间、拍品、竞拍规则、开始/取消竞拍、订单查看。
- 用户端：直播间浏览、报名、实时出价、竞价排名、订单支付。
- 交易链路：报名冻结 10% 保证金、Redis 原子出价、RabbitMQ 异步持久化、延时竞拍、封顶价自动成交。
- 支持 REST API 和 /ws SockJS/STOMP WebSocket。

## 2. 技术栈与版本

| 层 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 2.7.18、Maven 多模块 |
| ORM | MyBatis-Plus 3.5.5 |
| 数据库 | MySQL 8.0 |
| 缓存/锁 | Redis 7（Redis 6.2+ 也可）、Redisson 3.23.5 |
| 消息队列 | RabbitMQ、Publisher Confirm、持久化队列、手动 ACK、重试与 DLQ |
| 实时通信 | Spring WebSocket、STOMP、SockJS |
| 鉴权 | JWT（Authorization: Bearer token） |
| 前端 | React 19、TypeScript 6、Vite 8、Ant Design 6、Zustand |

Vite 8 要求 Node.js 20.19+（或 22.12+）。后端和压测服务建议使用 Java 17。

## 3. 目录

```text
server/          Spring Boot 多模块后端（最终运行 dy-api）
frontend-user/   用户端 React 应用
frontend-admin/  主播管理端 React 应用
docs/init.sql    MySQL 初始化/迁移脚本
deploy/          压测部署用 Dockerfile、Compose 和环境变量示例
```

## 4. 配置约定

server/dy-api/src/main/resources/application.yml 被 .gitignore 忽略，不要把服务器密码写进 Git。生产/压测环境通过环境变量覆盖配置：

```bash
SPRING_DATASOURCE_URL='jdbc:mysql://mysql:3306/dy_live_auction?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
SPRING_DATASOURCE_USERNAME=auction
SPRING_DATASOURCE_PASSWORD='change-this-password'
REDIS_SDK_CONFIG_HOST=redis
REDIS_SDK_CONFIG_PORT=6379
REDIS_SDK_CONFIG_PASSWORD='change-this-password'
RABBITMQ_HOST=124.222.245.166
RABBITMQ_PORT=5672
RABBITMQ_USERNAME=admin
RABBITMQ_PASSWORD='change-this-password'
RABBITMQ_VHOST=/
AUCTION_BID_REDIS_LUA_ENABLED=true
AUCTION_PAYMENT_SIMULATION_CONTROL_ENABLED=false
```

JWT 密钥在进程启动时随机生成，重启后旧 Token 会失效；压测期间不要重启后端。RabbitMQ 出价事件使用持久化主队列、手动 ACK 和最多 5 次投递，最终失败进入 `auction.bid.dlq`。单个热点竞拍的低价、竞拍结束等业务拒绝属于正常业务结果，不应直接当成系统错误。

## 5. 本地启动

### 5.1 初始化 MySQL、Redis 和 RabbitMQ

```bash
mysql -u root -p < docs/init.sql
redis-server --appendonly yes --appendfsync everysec
export RABBITMQ_PASSWORD='your-rabbitmq-password'
```

### 5.2 启动后端

```bash
cd server
mvn -DskipTests package
java -jar dy-api/target/dy-api-1.0.0-SNAPSHOT.jar
```

验证：

```bash
curl http://127.0.0.1:8080/api/health
```

API 文档地址：http://127.0.0.1:8080/doc.html。

### 5.3 启动前端（可选）

```bash
cd frontend-user   # 用户端，默认 Vite 端口
npm ci
npm run dev

cd ../frontend-admin
npm ci
npm run dev
```

## 6. Ubuntu 服务器快速部署（压测推荐）

Ubuntu 服务器运行后端、MySQL 和 Redis，并连接外部 RabbitMQ；本机 Windows 只运行压测客户端。MySQL/Redis 不映射公网端口，只开放后端压测端口。

部署文件位于 deploy/：

- deploy/compose.perf.yml：MySQL、Redis、后端三服务；
- deploy/Dockerfile.backend：从仓库根目录构建 dy-api；
- deploy/.env.perf.example：密码和端口示例。

### 6.1 Ubuntu 安装 Docker

```bash
sudo apt update
sudo apt install -y ca-certificates curl
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $(id -un)
newgrp docker
docker compose version
```

### 6.2 将项目上传到服务器

在 Windows PowerShell 中执行（把路径和服务器地址替换成自己的）：

```powershell
tar.exe -czf C:\Temp\dy-live-auction.tgz `
  --exclude=.git --exclude=target --exclude=node_modules `
  --exclude=server/dy-api/src/main/resources/application.yml `
  -C E:\java_code\BigProj\dy_live_auction_weiba .
scp C:\Temp\dy-live-auction.tgz user@SERVER_IP:/tmp/
```

Ubuntu 上解压：

```bash
sudo mkdir -p /opt/dy-live-auction
sudo tar -xzf /tmp/dy-live-auction.tgz -C /opt/dy-live-auction
sudo chown -R $(id -un):$(id -gn) /opt/dy-live-auction
cd /opt/dy-live-auction
```

### 6.3 配置并启动压测环境

```bash
cp deploy/.env.perf.example deploy/.env.perf
chmod 600 deploy/.env.perf
vi deploy/.env.perf                 # 修改数据库、Redis、RabbitMQ 密码和对外端口

docker compose --env-file deploy/.env.perf \
  -f deploy/compose.perf.yml up -d --build
docker compose --env-file deploy/.env.perf \
  -f deploy/compose.perf.yml ps
curl http://127.0.0.1:8080/api/health
```

首次构建会下载 Maven 和基础镜像，通常需要数分钟。后端容器从仓库根目录构建，已经修正旧 docs/deploy/docker-compose.yml 的相对路径问题；旧 Compose 文件不建议直接使用。

常用运维命令：

```bash
docker compose --env-file deploy/.env.perf -f deploy/compose.perf.yml logs -f backend
docker compose --env-file deploy/.env.perf -f deploy/compose.perf.yml restart backend
docker compose --env-file deploy/.env.perf -f deploy/compose.perf.yml down
# 仅在确认要清空数据时执行：
docker compose --env-file deploy/.env.perf -f deploy/compose.perf.yml down -v
```

### 6.4 防火墙和资源

只放行 SSH 和后端压测端口（默认 8080；如果修改 BACKEND_PORT，请同步修改防火墙规则）：

```bash
sudo ufw allow OpenSSH
sudo ufw allow 8080/tcp
sudo ufw enable
```

压测时同时观察 docker stats、后端日志、MySQL 慢查询、Redis Outbox 积压、RabbitMQ 主队列/重试队列/DLQ 深度和消费者 ACK 速率。不要把 MySQL/Redis 端口暴露到公网。

## 7. API 与压测入口

主要接口：

| 场景 | 方法 | 路径 |
| --- | --- | --- |
| 健康检查 | GET | /api/health |
| 注册/登录 | POST | /api/auth/register、/api/auth/login |
| 房间/拍品查询 | GET | /api/rooms、/api/room/{roomId}/auctions |
| 报名 | POST | /api/auction/{id}/register |
| 出价 | POST | /api/auction/{id}/bid |
| 竞价排名 | GET | /api/auction/{id}/ranking |
| 订单支付 | POST | /api/order/{id}/pay |
| WebSocket | SockJS/STOMP | /ws，发送 /app/bid，订阅 /topic/auction/{roomId} |

登录后把返回 Token 放入 Authorization: Bearer token。出价 JSON 示例：

```json
{
  "amount": 850.00,
  "requestId": "load-test-user-000001-000001"
}
```

同一次重试必须复用同一个 requestId（最长 64 个字符），避免把网络重试误判为多次出价。

### 7.1 工具选择

推荐 Windows 使用 k6：

- HTTP、WebSocket、阶段性加压和阈值都支持；
- 脚本可提交 Git，结果可输出 JSON/CSV；
- 单机足够发起本项目常见的数百到数千并发，超出后再考虑多压测机。

### 7.2 压测顺序

1. 先用 1 个用户验证注册、登录、报名、出价和支付完整链路。
2. 只压 /api/health 和查询接口，确认服务器网络/网关基线。
3. 再压单个热点拍品的出价，阶段建议 10 -> 50 -> 100 -> 200 VUs，每阶段至少 2～5 分钟。
4. 最后增加多个拍品/房间，观察数据库连接池、Redis CPU、RabbitMQ 队列积压和落库延迟。

PowerShell 示例：

```powershell
k6 run -e BASE_URL=http://SERVER_IP:8080 --vus 50 --duration 2m .\loadtest\your-script.js
k6 run -e BASE_URL=http://SERVER_IP:8080 --out json=.\result.json .\loadtest\your-script.js
```

不要只看 HTTP 状态码：全局异常处理会把部分业务异常包装成 HTTP 400，应同时检查响应体 code。低于当前价、重复请求、竞拍已结束等是预期业务拒绝；Redis/RabbitMQ 不可用、`auction.bid.dlq` 增长、5xx、超时和数据未落库才是系统问题。

## 8. 开发验证

```bash
cd server
mvn test
cd ../frontend-user && npm test
cd ../frontend-admin && npm test
```

提交前确认没有把密码、application.yml、deploy/.env.perf 或构建产物加入 Git。
