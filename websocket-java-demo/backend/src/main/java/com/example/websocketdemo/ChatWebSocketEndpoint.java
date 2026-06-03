package com.example.websocketdemo;

import java.io.IOException;
import java.net.URLDecoder;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;
import javax.websocket.CloseReason;
import javax.websocket.OnClose;
import javax.websocket.OnError;
import javax.websocket.OnMessage;
import javax.websocket.OnOpen;
import javax.websocket.Session;
import javax.websocket.server.ServerEndpoint;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

@Component
@ServerEndpoint("/ws/chat")
public class ChatWebSocketEndpoint {
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final AtomicLong SERVER_SEQ = new AtomicLong(1);

    /*
     * Demo 用的 token 白名单。
     *
     * 浏览器原生 WebSocket 不能像 fetch 一样自定义 Authorization 请求头，
     * 所以这个 demo 用 ws://localhost:8084/ws/chat?token=alice-token 来演示 query token 鉴权。
     */
    private static final Map<String, String> TOKEN_USERS = createTokenUsers();

    /*
     * 固定群：群成员是后端提前定义好的。
     *
     * 群聊更像“组织关系”，例如调度组、一中队、二中队。
     */
    private static final Map<String, Set<String>> GROUP_MEMBERS = createGroupMembers();

    /*
     * 当前在线用户：username -> 多个 Session。
     *
     * 一个用户可能打开多个浏览器标签页，所以这里不是 username -> 单个 Session。
     */
    private static final Map<String, Set<Session>> USER_SESSIONS = new ConcurrentHashMap<String, Set<Session>>();

    /*
     * 动态房间：roomId -> 多个 Session。
     *
     * 房间更像“当前正在关注同一个场景的人”，用户进入页面/房间后加入，离开后退出。
     */
    private static final Map<String, Set<Session>> ROOM_SESSIONS = new ConcurrentHashMap<String, Set<Session>>();

    /*
     * 学习用去重集合：记录已经处理过的业务 messageId。
     *
     * 真实项目里通常会把 messageId 存到 Redis 或数据库，并设置过期时间。
     */
    private static final Set<String> PROCESSED_MESSAGE_IDS = ConcurrentHashMap.newKeySet();

    @OnOpen
    public void onOpen(Session session) throws IOException {
        String token = queryParam(session.getQueryString(), "token");
        String username = TOKEN_USERS.get(token);

        if (username == null) {
            sendTo(session, errorJson("token 无效，请使用 alice-token、bob-token 或 carol-token"));
            session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, "invalid token"));
            return;
        }

        session.getUserProperties().put("username", username);
        addUserSession(username, session);

        sendTo(session, systemJson("鉴权成功，当前用户：" + username));
        broadcastSystem(username + " 上线了");
    }

    @OnMessage
    public void onMessage(String message, Session session) {
        try {
            ClientMessage clientMessage = OBJECT_MAPPER.readValue(message, ClientMessage.class);
            String username = username(session);

            if ("ping".equals(clientMessage.getType())) {
                sendTo(session, toJson(newMessage("pong", "system", "pong")));
                return;
            }

            if ("direct".equals(clientMessage.getType())) {
                handleDirectMessage(username, clientMessage, session);
                return;
            }

            if ("group".equals(clientMessage.getType())) {
                handleGroupMessage(username, clientMessage, session);
                return;
            }

            if ("joinRoom".equals(clientMessage.getType())) {
                handleJoinRoom(username, clientMessage, session);
                return;
            }

            if ("leaveRoom".equals(clientMessage.getType())) {
                handleLeaveRoom(username, clientMessage, session);
                return;
            }

            if ("room".equals(clientMessage.getType())) {
                handleRoomMessage(username, clientMessage, session);
                return;
            }

            sendTo(session, errorJson("未知消息类型：" + clientMessage.getType()));
        } catch (Exception e) {
            sendTo(session, errorJson("消息格式错误"));
        }
    }

    @OnClose
    public void onClose(Session session) {
        String username = username(session);
        removeUserSession(username, session);
        removeFromAllRooms(session);

        if (username != null) {
            broadcastSystem(username + " 下线了");
        }
    }

    @OnError
    public void onError(Session session, Throwable error) {
        String username = username(session);
        System.out.println("WebSocket error from " + (username == null ? "unknown" : username) + ": " + error.getMessage());
    }

    private static void handleDirectMessage(String username, ClientMessage clientMessage, Session session) {
        String toUser = safeContent(clientMessage.getToUser());

        if (toUser.length() == 0) {
            sendTo(session, errorJson("单聊需要选择接收人"));
            return;
        }

        if (!USER_SESSIONS.containsKey(toUser)) {
            sendTo(session, errorJson(toUser + " 当前不在线"));
            return;
        }

        if (isDuplicate(clientMessage, session)) {
            return;
        }

        ServerMessage serverMessage = newMessage("direct", username, safeContent(clientMessage.getContent()));
        serverMessage.setMessageId(clientMessage.getMessageId());
        serverMessage.setServerSeq(nextServerSeq());
        serverMessage.setToUser(toUser);

        String json = toJson(serverMessage);
        sendToUser(toUser, json);

        if (!username.equals(toUser)) {
            sendToUser(username, json);
        }

        sendAck(session, clientMessage, serverMessage.getServerSeq(), "单聊消息已处理");
    }

    private static void handleGroupMessage(String username, ClientMessage clientMessage, Session session) {
        String groupId = safeContent(clientMessage.getGroupId());
        Set<String> members = GROUP_MEMBERS.get(groupId);

        if (members == null) {
            sendTo(session, errorJson("群不存在：" + groupId));
            return;
        }

        if (!members.contains(username)) {
            sendTo(session, errorJson("你不是 " + groupId + " 的成员"));
            return;
        }

        if (isDuplicate(clientMessage, session)) {
            return;
        }

        ServerMessage serverMessage = newMessage("group", username, safeContent(clientMessage.getContent()));
        serverMessage.setMessageId(clientMessage.getMessageId());
        serverMessage.setServerSeq(nextServerSeq());
        serverMessage.setGroupId(groupId);

        String json = toJson(serverMessage);
        for (String member : members) {
            sendToUser(member, json);
        }

        sendAck(session, clientMessage, serverMessage.getServerSeq(), "群聊消息已处理");
    }

    private static void handleJoinRoom(String username, ClientMessage clientMessage, Session session) {
        String roomId = safeContent(clientMessage.getRoomId());

        if (roomId.length() == 0) {
            sendTo(session, errorJson("房间 ID 不能为空"));
            return;
        }

        getRoomSessions(roomId).add(session);
        session.getUserProperties().put("room:" + roomId, Boolean.TRUE);
        sendToRoom(roomId, systemJson(username + " 加入房间 " + roomId));
    }

    private static void handleLeaveRoom(String username, ClientMessage clientMessage, Session session) {
        String roomId = safeContent(clientMessage.getRoomId());
        Set<Session> sessions = ROOM_SESSIONS.get(roomId);

        if (sessions != null) {
            sessions.remove(session);
            session.getUserProperties().remove("room:" + roomId);
            sendToRoom(roomId, systemJson(username + " 离开房间 " + roomId));
        }

        sendTo(session, systemJson("你已离开房间 " + roomId));
    }

    private static void handleRoomMessage(String username, ClientMessage clientMessage, Session session) {
        String roomId = safeContent(clientMessage.getRoomId());
        Set<Session> sessions = ROOM_SESSIONS.get(roomId);

        if (sessions == null || !sessions.contains(session)) {
            sendTo(session, errorJson("你还没有加入房间 " + roomId));
            return;
        }

        if (isDuplicate(clientMessage, session)) {
            return;
        }

        ServerMessage serverMessage = newMessage("room", username, safeContent(clientMessage.getContent()));
        serverMessage.setMessageId(clientMessage.getMessageId());
        serverMessage.setServerSeq(nextServerSeq());
        serverMessage.setRoomId(roomId);
        sendToRoom(roomId, toJson(serverMessage));
        sendAck(session, clientMessage, serverMessage.getServerSeq(), "房间消息已处理");
    }

    private static boolean isDuplicate(ClientMessage clientMessage, Session session) {
        String messageId = safeContent(clientMessage.getMessageId());

        if (messageId.length() == 0) {
            sendTo(session, errorJson("业务消息缺少 messageId"));
            return true;
        }

        if (!PROCESSED_MESSAGE_IDS.add(messageId)) {
            ServerMessage ack = newMessage("ack", "system", "重复消息已忽略");
            ack.setMessageId(messageId);
            sendTo(session, toJson(ack));
            return true;
        }

        return false;
    }

    private static void sendAck(Session session, ClientMessage clientMessage, Long serverSeq, String content) {
        ServerMessage ack = newMessage("ack", "system", content);
        ack.setMessageId(clientMessage.getMessageId());
        ack.setServerSeq(serverSeq);
        sendTo(session, toJson(ack));
    }

    private static void sendToUser(String username, String message) {
        Set<Session> sessions = USER_SESSIONS.get(username);
        if (sessions == null) {
            return;
        }

        for (Session session : sessions) {
            sendTo(session, message);
        }
    }

    private static void sendToRoom(String roomId, String message) {
        Set<Session> sessions = ROOM_SESSIONS.get(roomId);
        if (sessions == null) {
            return;
        }

        for (Session session : sessions) {
            sendTo(session, message);
        }
    }

    private static void broadcastSystem(String content) {
        String json = systemJson(content);
        for (Set<Session> sessions : USER_SESSIONS.values()) {
            for (Session session : sessions) {
                sendTo(session, json);
            }
        }
    }

    private static void sendTo(Session session, String message) {
        if (session == null || !session.isOpen()) {
            return;
        }

        try {
            session.getBasicRemote().sendText(message);
        } catch (IOException e) {
            System.out.println("Send message failed: " + e.getMessage());
        }
    }

    private static void addUserSession(String username, Session session) {
        getUserSessions(username).add(session);
    }

    private static void removeUserSession(String username, Session session) {
        if (username == null) {
            return;
        }

        Set<Session> sessions = USER_SESSIONS.get(username);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                USER_SESSIONS.remove(username);
            }
        }
    }

    private static Set<Session> getUserSessions(String username) {
        if (!USER_SESSIONS.containsKey(username)) {
            USER_SESSIONS.put(username, new CopyOnWriteArraySet<Session>());
        }
        return USER_SESSIONS.get(username);
    }

    private static Set<Session> getRoomSessions(String roomId) {
        if (!ROOM_SESSIONS.containsKey(roomId)) {
            ROOM_SESSIONS.put(roomId, new CopyOnWriteArraySet<Session>());
        }
        return ROOM_SESSIONS.get(roomId);
    }

    private static void removeFromAllRooms(Session session) {
        for (Set<Session> sessions : ROOM_SESSIONS.values()) {
            sessions.remove(session);
        }
    }

    private static String queryParam(String queryString, String key) {
        if (queryString == null || queryString.length() == 0) {
            return null;
        }

        String[] pairs = queryString.split("&");
        for (String pair : pairs) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2 && key.equals(parts[0])) {
                try {
                    return URLDecoder.decode(parts[1], "UTF-8");
                } catch (Exception e) {
                    return parts[1];
                }
            }
        }

        return null;
    }

    private static String username(Session session) {
        if (session == null) {
            return null;
        }

        Object username = session.getUserProperties().get("username");
        return username == null ? null : String.valueOf(username);
    }

    private static ServerMessage newMessage(String type, String user, String content) {
        return new ServerMessage(type, user, content, now());
    }

    private static Long nextServerSeq() {
        return SERVER_SEQ.getAndIncrement();
    }

    private static String systemJson(String content) {
        return toJson(newMessage("system", "system", content));
    }

    private static String errorJson(String content) {
        return toJson(newMessage("error", "system", content));
    }

    private static String now() {
        return LocalTime.now().format(TIME_FORMATTER);
    }

    private static String safeContent(String content) {
        return content == null ? "" : content.trim();
    }

    private static String toJson(Object data) {
        try {
            return OBJECT_MAPPER.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            return "{\"type\":\"error\",\"content\":\"服务端消息转换失败\"}";
        }
    }

    private static Map<String, String> createTokenUsers() {
        Map<String, String> tokens = new HashMap<String, String>();
        tokens.put("alice-token", "alice");
        tokens.put("bob-token", "bob");
        tokens.put("carol-token", "carol");
        return Collections.unmodifiableMap(tokens);
    }

    private static Map<String, Set<String>> createGroupMembers() {
        Map<String, Set<String>> groups = new HashMap<String, Set<String>>();
        groups.put("dispatch", new HashSet<String>(Arrays.asList("alice", "bob", "carol")));
        groups.put("station-a", new HashSet<String>(Arrays.asList("alice", "bob")));
        groups.put("station-b", new HashSet<String>(Collections.singletonList("carol")));
        return Collections.unmodifiableMap(groups);
    }
}
