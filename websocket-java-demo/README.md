# WebSocket Java Demo

这是一个最小的前后端分离 WebSocket 示例：

- 后端：Java 8 + Spring Boot 2.7，提供 `ws://localhost:8080/ws/chat`
- 前端：原生 HTML/CSS/JavaScript，通过浏览器 WebSocket API 连接后端

## 运行后端

进入后端目录：

```powershell
cd websocket-java-demo/backend
```

启动服务：

```powershell
mvn -s settings.xml spring-boot:run
```

这里的 `settings.xml` 会把 Maven 依赖缓存放到当前 demo 目录，避免使用全局 Maven 仓库时遇到权限问题。

后端启动后，WebSocket 地址是：

```text
ws://localhost:8080/ws/chat
```

## 运行前端

直接用浏览器打开：

```text
websocket-java-demo/frontend/index.html
```

可以打开多个浏览器窗口测试实时通信效果。建议这样测试：

1. 第一个窗口选择 `alice-token` 并连接。
2. 第二个窗口选择 `bob-token` 并连接。
3. 第三个窗口选择 `carol-token` 并连接。
4. 用单聊给某个在线用户发消息。
5. 用群聊给 `dispatch`、`station-a` 或 `station-b` 发消息。
6. 多个窗口输入同一个房间 ID，例如 `room-1`，点击加入后再发送房间消息。

## Demo 账号

这个 demo 使用 query token 模拟鉴权：

```text
ws://localhost:8084/ws/chat?token=alice-token
```

可用 token：

```text
alice-token -> alice
bob-token   -> bob
carol-token -> carol
```

`bad-token` 会触发鉴权失败。

## 消息类型

前端发送给后端的消息都是 JSON 字符串。

单聊：

```json
{
  "type": "direct",
  "messageId": "alice-token-1710000000000-1",
  "toUser": "bob",
  "content": "hello"
}
```

群聊：

```json
{
  "type": "group",
  "messageId": "alice-token-1710000000000-2",
  "groupId": "dispatch",
  "content": "hello group"
}
```

加入房间：

```json
{
  "type": "joinRoom",
  "roomId": "room-1"
}
```

房间消息：

```json
{
  "type": "room",
  "messageId": "alice-token-1710000000000-3",
  "roomId": "room-1",
  "content": "hello room"
}
```

心跳：

```json
{
  "type": "ping"
}
```

## 消息确认、顺序和去重

这个 demo 也演示了三个真实项目里常见的概念。

`messageId`：前端发送业务消息时生成的唯一 ID，用来标识“这是哪一条消息”。

`ack`：后端处理成功后返回确认消息，表示这条消息已经被服务端处理。

```json
{
  "type": "ack",
  "messageId": "alice-token-1710000000000-1",
  "serverSeq": 1,
  "content": "单聊消息已处理"
}
```

`serverSeq`：后端给已经确认处理的业务消息生成的递增序号，用来表示服务端确认后的顺序。

去重：后端会记录已经处理过的 `messageId`。如果同一个 `messageId` 再发一次，后端会返回 ack，但不会重复广播业务消息。

## 代码入口

- 后端启动类：`backend/src/main/java/com/example/websocketdemo/WebSocketDemoApplication.java`
- WebSocket 服务端：`backend/src/main/java/com/example/websocketdemo/ChatWebSocketEndpoint.java`
- 前端页面：`frontend/index.html`

## 你可以重点看什么

- 前端 `new WebSocket("ws://localhost:8084/ws/chat?token=alice-token")`
- 前端的 `open`、`message`、`close`、`error` 事件
- 后端的 `@ServerEndpoint("/ws/chat")`
- 后端的 `@OnOpen`、`@OnMessage`、`@OnClose`、`@OnError`
- query token 如何在 `@OnOpen` 中鉴权
- `USER_SESSIONS` 如何实现单聊
- `GROUP_MEMBERS` 如何实现固定群聊
- `ROOM_SESSIONS` 如何实现动态房间
