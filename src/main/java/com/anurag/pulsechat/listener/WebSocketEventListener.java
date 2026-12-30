package com.anurag.pulsechat.listener;

import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.MessageType;
import com.anurag.pulsechat.model.PresenceEvent;
import com.anurag.pulsechat.model.SessionInfo;
import com.anurag.pulsechat.service.RoomRegistry;
import com.anurag.pulsechat.service.SessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Listens to Spring's WebSocket session lifecycle events to keep in-memory
 * topic subscriptions, presence rosters, and JOIN/LEAVE system broadcasts
 * strictly consistent with zero memory leaks on abrupt browser disconnects.
 */
@Component
public class WebSocketEventListener {

    private static final Logger log = LoggerFactory.getLogger(WebSocketEventListener.class);
    private static final String ROOM_TOPIC_PREFIX = "/topic/rooms/";

    // Maps (sessionId -> (subscriptionId -> roomId)) so UNSUBSCRIBE frames map back to rooms
    private final ConcurrentHashMap<String, Map<String, String>> subscriptionRooms = new ConcurrentHashMap<>();

    private final SessionRegistry sessionRegistry;
    private final RoomRegistry roomRegistry;
    private final SimpMessagingTemplate messagingTemplate;

    public WebSocketEventListener(SessionRegistry sessionRegistry,
                                  RoomRegistry roomRegistry,
                                  SimpMessagingTemplate messagingTemplate) {
        this.sessionRegistry = sessionRegistry;
        this.roomRegistry = roomRegistry;
        this.messagingTemplate = messagingTemplate;
    }

    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        String destination = accessor.getDestination();
        String subscriptionId = accessor.getSubscriptionId();

        if (sessionId == null || destination == null) {
            return;
        }

        String roomId = extractRoomId(destination);
        if (roomId == null) {
            return;
        }

        if (subscriptionId != null) {
            subscriptionRooms
                    .computeIfAbsent(sessionId, k -> new ConcurrentHashMap<>())
                    .put(subscriptionId, roomId);
        }

        boolean newlyJoined = sessionRegistry.subscribeRoom(sessionId, roomId);
        broadcastPresence(roomId);

        if (newlyJoined) {
            sessionRegistry.find(sessionId).ifPresent(session -> {
                ChatMessage joinMsg = new ChatMessage(
                        UUID.randomUUID().toString(),
                        roomId,
                        MessageType.JOIN,
                        session.displayName(),
                        session.sessionId(),
                        session.avatarColor(),
                        session.displayName() + " joined #" + roomId,
                        System.currentTimeMillis()
                );
                roomRegistry.appendMessage(roomId, joinMsg);
                messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + roomId, joinMsg);
            });
        }
    }

    @EventListener
    public void onUnsubscribe(SessionUnsubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        String subscriptionId = accessor.getSubscriptionId();
        if (sessionId == null || subscriptionId == null) {
            return;
        }

        Map<String, String> subs = subscriptionRooms.get(sessionId);
        if (subs == null) {
            return;
        }
        String roomId = subs.remove(subscriptionId);
        if (subs.isEmpty()) {
            subscriptionRooms.remove(sessionId, subs);
        }
        if (roomId == null) {
            return;
        }

        boolean stillInRoom = subs.containsValue(roomId);
        if (!stillInRoom) {
            sessionRegistry.unsubscribeRoom(sessionId, roomId);
            broadcastPresence(roomId);
        }
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        if (sessionId == null) {
            return;
        }
        subscriptionRooms.remove(sessionId);

        Optional<SessionInfo> removedOpt = sessionRegistry.remove(sessionId);
        if (removedOpt.isEmpty()) {
            return;
        }

        SessionInfo removed = removedOpt.get();
        log.info("STOMP DISCONNECT session={} user='{}' rooms={}",
                shortId(sessionId), removed.displayName(), removed.activeRooms());

        for (String roomId : removed.activeRooms()) {
            ChatMessage leaveMsg = new ChatMessage(
                    UUID.randomUUID().toString(),
                    roomId,
                    MessageType.LEAVE,
                    removed.displayName(),
                    removed.sessionId(),
                    removed.avatarColor(),
                    removed.displayName() + " left #" + roomId,
                    System.currentTimeMillis()
            );
            roomRegistry.appendMessage(roomId, leaveMsg);
            messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + roomId, leaveMsg);
            broadcastPresence(roomId);
        }
    }

    public void broadcastPresence(String roomId) {
        var members = sessionRegistry.getRoomMembers(roomId);
        PresenceEvent event = new PresenceEvent(
                roomId,
                members.size(),
                members,
                System.currentTimeMillis()
        );
        messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + roomId + "/presence", event);
    }

    private static String extractRoomId(String destination) {
        if (!destination.startsWith(ROOM_TOPIC_PREFIX)) {
            return null;
        }
        String remainder = destination.substring(ROOM_TOPIC_PREFIX.length());
        // Only treat direct room message topics (/topic/rooms/{roomId}) as membership joins
        if (remainder.isEmpty() || remainder.contains("/")) {
            return null;
        }
        return RoomRegistry.normalizeRoomId(remainder);
    }

    private static String shortId(String id) {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }
}
