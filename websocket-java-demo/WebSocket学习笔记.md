# WebSocket 学习笔记

这份笔记配合当前 demo 阅读：

- 后端：`backend/src/main/java/com/example/websocketdemo/ChatWebSocketEndpoint.java`
- 前端：`frontend/index.html`

## 1. WebSocket 是什么

WebSocket 是一种应用层协议，用来在浏览器和服务器之间建立一条长期保持的双向通信通道。

普通 HTTP 更像：

```text
浏览器请求一次 -> 服务器响应一次
```

WebSocket 更像：

```text
连接建立后，浏览器和服务器都可以随时发消息
```

它适合：

- 聊天
- 实时通知
- 多人协作
- 实时状态更新
- 游戏
- 调度、监控、告警等需要服务端主动推送的场景

不适合把所有普通接口都替换掉。普通查询、保存、删除、分页列表，通常继续用 HTTP 更清晰。

## 2. WebSocket 和 HTTP 的关系

WebSocket 建立连接时会先走一次 HTTP Upgrade 握手。

大致过程：

```text
浏览器发起 HTTP Upgrade 请求
服务器返回 101 Switching Protocols
双方开始在同一条 TCP 连接上传输 WebSocket 帧
```

所以：

```text
WebSocket 属于应用层协议
WebSocket 建立在 TCP 之上
WebSocket 连接建立时借用了 HTTP 握手
连接建立后就不再是普通 HTTP 请求-响应模型
```

## 3. WebSocket 和 TCP ack 的关系

TCP 本身有 ack，但 TCP ack 确认的是字节流可靠到达。

它不关心：

- 消息是不是合法 JSON
- 用户有没有权限
- 业务是否处理成功
- 消息有没有入库
- 消息有没有广播给目标用户

所以可以这样理解：

```text
TCP ack 保证“送到了”
业务 ack 保证“办成了”
```

HTTP 通常不需要手动 ack，是因为 HTTP response 天然承担了确认作用：

```text
request -> response
```

WebSocket 是连续消息流，消息之间不天然绑定，所以如果业务上需要知道某条消息是否处理成功，就要自己设计 ack。

## 4. SSE 和 WebSocket 怎么选

SSE 是 Server-Sent Events，适合服务端单向推送。

```text
SSE：服务器 -> 浏览器
WebSocket：浏览器 <-> 服务器
```

如果只是车辆状态、订单状态、通知、日志这种“后端推给前端”的场景，SSE 很合适。

如果前端和后端需要通过同一条连接频繁双向通信，比如聊天、协作、实时控制，WebSocket 更合适。

一个实用判断：

```text
普通操作：HTTP
只要服务端推送：SSE
双方都要持续发消息：WebSocket
```

WebSocket 不是 SSE 的升级版。它更强，但也更重。

WebSocket 多出来的负担包括：

- 连接管理
- 鉴权
- 心跳
- 重连
- 消息协议设计
- ack
- 去重
- 顺序
- 多实例部署时的连接分布问题

## 5. 当前 demo 的功能

当前 demo 已经包含：

- query token 鉴权
- JSON 消息协议
- 单聊
- 固定群聊
- 动态房间
- 心跳 ping/pong
- 自动重连
- messageId
- ack
- serverSeq
- 简单去重

可用 token：

```text
alice-token -> alice
bob-token   -> bob
carol-token -> carol
```

连接地址类似：

```text
ws://localhost:8084/ws/chat?token=alice-token
```

## 6. query token 鉴权

浏览器原生 WebSocket 不能像 `fetch` 一样自定义请求头。

HTTP 请求可以这样：

```js
fetch("/api/user", {
  headers: {
    Authorization: "Bearer xxx"
  }
});
```

但 WebSocket 不能直接这样加 `Authorization` 请求头：

```js
new WebSocket("ws://localhost:8084/ws/chat");
```

所以 WebSocket 常见鉴权方式有：

- query token
- Cookie
- 连接后第一条消息发送 auth 信息

当前 demo 使用 query token：

```js
new WebSocket("ws://localhost:8084/ws/chat?token=alice-token");
```

后端在 `@OnOpen` 里解析 token：

```java
String token = queryParam(session.getQueryString(), "token");
String username = TOKEN_USERS.get(token);
```

如果 token 无效，后端会关闭连接。

真实项目里如果使用 query token，要注意：

- 使用 `wss://`
- token 不要太长寿
- 后端日志尽量不要记录完整 URL

## 7. JSON 消息协议

WebSocket 传输的是文本或二进制数据。这个 demo 统一使用 JSON 字符串。

前端发送对象前要转成字符串：

```js
socket.send(JSON.stringify(message));
```

前端收到消息后再解析：

```js
const message = JSON.parse(event.data);
```

为什么要用 JSON？

因为 WebSocket 只是通道，业务含义要靠自己约定。

比如：

```json
{
  "type": "direct",
  "toUser": "bob",
  "content": "hello"
}
```

其中 `type` 表示消息类型，后端根据 `type` 决定怎么处理。

## 8. 单聊

单聊的目标是把消息发给某一个用户。

前端消息：

```json
{
  "type": "direct",
  "messageId": "alice-token-1710000000000-1",
  "toUser": "bob",
  "content": "hello"
}
```

后端核心结构：

```java
Map<String, Set<Session>> USER_SESSIONS
```

含义：

```text
用户名 -> 这个用户当前打开的所有 WebSocket 连接
```

为什么是 `Set<Session>`，不是单个 `Session`？

因为同一个用户可能打开多个浏览器标签页。

发送单聊时：

```text
找到 toUser 的所有连接
给这些连接发送消息
如果发送人和接收人不是同一个，也给发送人自己的连接发一份
```

## 9. 群聊

群聊的特点是成员关系比较固定。

当前 demo 里有几个固定群：

```text
dispatch：alice / bob / carol
station-a：alice / bob
station-b：carol
```

前端消息：

```json
{
  "type": "group",
  "messageId": "alice-token-1710000000000-2",
  "groupId": "dispatch",
  "content": "hello group"
}
```

后端核心结构：

```java
Map<String, Set<String>> GROUP_MEMBERS
```

含义：

```text
群 ID -> 群成员用户名
```

群聊发送流程：

```text
检查群是否存在
检查发送人是否是群成员
遍历群成员
给每个在线成员的 Session 发送消息
```

## 10. 房间

房间通常表示“当前正在关注同一个场景的一批连接”。

比如：

- `room-1`
- `vehicle-888`
- `order-123`
- `doc-456`

前端加入房间：

```json
{
  "type": "joinRoom",
  "roomId": "room-1"
}
```

前端发送房间消息：

```json
{
  "type": "room",
  "messageId": "alice-token-1710000000000-3",
  "roomId": "room-1",
  "content": "hello room"
}
```

后端核心结构：

```java
Map<String, Set<Session>> ROOM_SESSIONS
```

含义：

```text
房间 ID -> 当前加入这个房间的连接
```

房间和群聊的区别：

```text
群聊：谁属于这个群
房间：谁当前在这个场景里
```

从代码结构看，它们都像：

```text
某个 key -> 一批连接
```

但业务语义不同。

## 11. topic 和房间的关系

topic 也很像房间，代码结构可能也是：

```text
topic -> sessions
```

区别在业务语义：

```text
room：围绕某个具体对象或场景
topic：围绕某一类事件
```

比如消防车辆管理页面：

```text
vehicle-status：车辆状态这一类事件
vehicle-888：某一辆车的详情页面
```

如果页面展示所有车辆状态，可以订阅：

```text
topic = vehicle-status
```

如果页面只看某一辆车，可以进入：

```text
room = vehicle-888
```

## 12. 心跳 ping/pong

长连接可能因为网络、代理、服务器重启等原因断开。

心跳用于确认连接还活着。

前端定时发送：

```json
{
  "type": "ping"
}
```

后端返回：

```json
{
  "type": "pong",
  "content": "pong"
}
```

这个 demo 只是演示心跳概念，没有做复杂的超时检测。

真实项目中可能会：

```text
记录最后一次 pong 时间
超过一段时间未响应就主动关闭连接
前端再触发重连
```

## 13. 自动重连

前端监听 `close` 事件：

```js
socket.addEventListener("close", () => {
  scheduleReconnect();
});
```

断开后延迟 3 秒重新连接。

注意：

- 用户手动断开时，不应该自动重连
- 鉴权失败时，不应该无限重连
- 真实项目可以做指数退避，例如 1 秒、2 秒、5 秒、10 秒

## 14. messageId

`messageId` 是前端给每条业务消息生成的唯一 ID。

作用：

- 标识这条消息
- 和后端 ack 对应
- 用来去重
- 方便排查日志

前端生成示例：

```js
const messageId = `${token}-${Date.now()}-${seq}`;
```

真实项目里可以用 UUID。

## 15. ack

WebSocket 本身没有业务 ack。

前端调用：

```js
socket.send(message);
```

只表示把消息交给浏览器发送队列，不表示后端业务处理成功。

所以当前 demo 里后端处理成功后会返回：

```json
{
  "type": "ack",
  "messageId": "alice-token-1710000000000-1",
  "serverSeq": 1,
  "content": "单聊消息已处理"
}
```

前端收到 ack 后，就知道这条消息服务端已经处理过。

可以理解为：

```text
WebSocket ack 是业务层确认
TCP ack 是传输层确认
```

MQ 里的 ack 也类似，是确认消费者已经处理了队列消息。

## 16. serverSeq

`serverSeq` 是服务端给已经处理成功的业务消息生成的递增序号。

作用：

- 表示服务端确认后的顺序
- 帮助前端理解最终消息顺序
- 比客户端本地发送顺序更权威

为什么需要它？

因为真实项目里可能出现：

- 网络断开后重发
- 多个客户端同时发送
- 服务端并发处理
- 前端本地显示顺序和服务端确认顺序不一致

可以粗略记：

```text
messageId 用来去重
serverSeq 用来排序
ack 用来确认
```

## 17. 去重

当前 demo 后端有一个学习用去重集合：

```java
Set<String> PROCESSED_MESSAGE_IDS
```

如果同一个 `messageId` 再发一次，后端会返回 ack，但不会重复广播业务消息。

真实项目中不会只用内存 Set，因为：

- 服务重启后数据丢失
- 多实例之间不共享
- 数据会无限增长

真实项目常见做法：

- Redis 保存 messageId，并设置过期时间
- 数据库保存消息记录
- MQ 消费端做幂等处理

这个 demo 的目标只是帮助理解概念。

## 18. 消防车辆管理页面怎么选

如果是：

```text
点击按钮修改车辆状态
修改成功后通知其他用户页面刷新车辆状态
```

推荐：

```text
状态修改：HTTP
实时推送：SSE 或复用已有 WebSocket 通道
```

不建议为了 WebSocket 而把普通状态修改接口也改成 WebSocket。

如果项目已经有统一 WebSocket 推送通道，并且已经接了 RabbitMQ，那么可以考虑复用：

```text
HTTP 修改车辆状态
后端发布车辆状态变化事件
RabbitMQ / 应用事件
WebSocket 推送给前端
```

WebSocket 更适合作为实时消息通道，而不是替代所有 HTTP 接口。

## 19. 当前 demo 可以怎么测试

1. 启动后端：

```powershell
cd websocket-java-demo/backend
mvn -s settings.xml spring-boot:run
```

2. 打开前端：

```text
websocket-java-demo/frontend/index.html
```

3. 打开多个浏览器窗口：

```text
窗口 1：alice-token
窗口 2：bob-token
窗口 3：carol-token
```

4. 测试：

- 单聊：alice 发给 bob
- 群聊：alice 发到 dispatch
- 群权限：alice 发到 station-b 会失败
- 房间：多个用户加入 room-1 后发送房间消息
- 鉴权失败：选择 bad-token
- ack：发送业务消息后观察 `[ACK]`
- serverSeq：观察消息前面的 `#1`、`#2`

## 20. 学习到这里够了吗

如果你的目标是：

```text
能看懂项目里的 WebSocket
知道什么时候用
知道怎么简单实现
知道真实项目有哪些坑
```

当前 demo 已经足够。

暂时不需要继续深入：

- WebSocket 集群
- Redis 分布式连接管理
- RabbitMQ 完整集成
- 离线消息
- 消息持久化
- 复杂权限系统
- 高并发压测

这些属于实时消息平台建设，不是 WebSocket 入门必须内容。

## 21. 最重要的几句话

WebSocket 不是 HTTP 的替代品。

WebSocket 是一条双向消息通道。

WebSocket 只负责传消息，消息的业务含义要自己设计。

TCP ack 保证“送到了”，业务 ack 保证“办成了”。

`messageId` 用来去重，`serverSeq` 用来排序，`ack` 用来确认。

群聊、房间、topic 的实现结构相似，但业务语义不同。

简单状态更新可以用 SSE；需要双向持续通信时再用 WebSocket。
