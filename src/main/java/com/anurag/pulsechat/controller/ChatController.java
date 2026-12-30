package com.anurag.pulsechat.controller;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.listener.WebSocketEventListener;
import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.MessageType;
import com.anurag.pulsechat.model.PingRequest;
import com.anurag.pulsechat.model.PongResponse;
import com.anurag.pulsechat.model.ReactionPayload;
import com.anurag.pulsechat.model.SessionInfo;
import com.anurag.pulsechat.model.TypingPayload;
import com.anurag.pulsechat.service.MetricsService;
import com.anurag.pulsechat.service.RoomRegistry;
import com.anurag.pulsechat.service.SessionRegistry;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Real-time STOMP message handlers driving PulseChat's full-duplex pub/sub routing.
 * Every hot-path operation executes purely in memory with zero database I/O.
 */
@Controller
public class ChatController {

    private static final String ROOM_TOPIC_PREFIX = "/topic/rooms/";

    private final RoomRegistry roomRegistry;
    private final SessionRegistry sessionRegistry;
    private final MetricsService metricsService;
    private final SimpMessagingTemplate messagingTemplate;
    private final WebSocketEventListener eventListener;
    private final PulseChatProperties properties;

    public ChatController(RoomRegistry roomRegistry,
                          SessionRegistry sessionRegistry,
                          MetricsService metricsService,
                          SimpMessagingTemplate messagingTemplate,
                          WebSocketEventListener eventListener,
                          PulseChatProperties properties) {
        this.roomRegistry = roomRegistry;
        this.sessionRegistry = sessionRegistry;
        this.metricsService = metricsService;
        this.messagingTemplate = messagingTemplate;
        this.eventListener = eventListener;
        this.properties = properties;
    }

    @MessageMapping("/rooms/{roomId}/send")
    public void sendMessage(@DestinationVariable String roomId,
                            @Payload ChatMessage incoming,
                            SimpMessageHeaderAccessor headerAccessor) {
        long startNs = System.nanoTime();
        String sessionId = headerAccessor.getSessionId();
        String normalizedRoom = RoomRegistry.normalizeRoomId(roomId);

        if (incoming == null || incoming.getContent() == null) {
            return;
        }
        String trimmed = incoming.getContent().trim();
        if (trimmed.isEmpty() || !roomRegistry.exists(normalizedRoom)) {
            return;
        }
        int maxLen = properties.getMaxMessageLength();
        if (trimmed.length() > maxLen) {
            trimmed = trimmed.substring(0, maxLen);
        }

        // Derive sender identity from server-side session registry (prevents header spoofing)
        Optional<SessionInfo> sessionOpt = sessionRegistry.find(sessionId);
        String senderName = sessionOpt.map(SessionInfo::displayName)
                .orElseGet(() -> SessionRegistry.sanitizeDisplayName(incoming.getSender(), sessionId));
        String avatarColor = sessionOpt.map(SessionInfo::avatarColor).orElse("#6366f1");

        ChatMessage outbound = new ChatMessage(
                UUID.randomUUID().toString(),
                normalizedRoom,
                MessageType.CHAT,
                senderName,
                sessionId != null ? sessionId : "anonymous",
                avatarColor,
                trimmed,
                System.currentTimeMillis()
        );

        // Optional reply-to quote metadata
        if (incoming.getReplyToId() != null && !incoming.getReplyToId().isBlank()) {
            roomRegistry.findMessage(normalizedRoom, incoming.getReplyToId()).ifPresent(target -> {
                outbound.setReplyToId(target.getId());
                outbound.setReplyToSender(target.getSender());
                String preview = target.getContent();
                if (preview != null && preview.length() > 90) {
                    preview = preview.substring(0, 87) + "...";
                }
                outbound.setReplyToPreview(preview);
            });
        }

        roomRegistry.appendMessage(normalizedRoom, outbound);
        if (sessionId != null) {
            sessionRegistry.recordMessageSent(sessionId);
        }

        double preDispatchMicros = MetricsService.round2((System.nanoTime() - startNs) / 1000.0);
        outbound.setServerDispatchMicros(preDispatchMicros);

        messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + normalizedRoom, outbound);

        long totalDispatchNanos = System.nanoTime() - startNs;
        metricsService.recordMessageRouted(totalDispatchNanos);
    }

    @MessageMapping("/rooms/{roomId}/typing")
    public void handleTyping(@DestinationVariable String roomId,
                             @Payload TypingPayload incoming,
                             SimpMessageHeaderAccessor headerAccessor) {
        String sessionId = headerAccessor.getSessionId();
        String normalizedRoom = RoomRegistry.normalizeRoomId(roomId);
        if (incoming == null || !roomRegistry.exists(normalizedRoom)) {
            return;
        }
        String senderName = sessionRegistry.find(sessionId)
                .map(SessionInfo::displayName)
                .orElseGet(() -> SessionRegistry.sanitizeDisplayName(incoming.sender(), sessionId));

        TypingPayload event = new TypingPayload(
                normalizedRoom,
                senderName,
                sessionId != null ? sessionId : "anonymous",
                incoming.typing()
        );
        messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + normalizedRoom + "/typing", event);
        metricsService.recordTypingEvent();
    }

    @MessageMapping("/rooms/{roomId}/react")
    public void handleReaction(@DestinationVariable String roomId,
                               @Payload ReactionPayload payload,
                               SimpMessageHeaderAccessor headerAccessor) {
        long startNs = System.nanoTime();
        String sessionId = headerAccessor.getSessionId();
        String normalizedRoom = RoomRegistry.normalizeRoomId(roomId);
        if (payload == null || payload.messageId() == null || payload.emoji() == null) {
            return;
        }
        String actor = sessionRegistry.find(sessionId)
                .map(SessionInfo::displayName)
                .orElse("Guest");

        Optional<ChatMessage> updatedOpt = roomRegistry.toggleReaction(
                normalizedRoom, payload.messageId(), payload.emoji(), actor);
        if (updatedOpt.isEmpty()) {
            return;
        }

        ChatMessage source = updatedOpt.get();
        ChatMessage reactionEvent = new ChatMessage(
                source.getId(),
                normalizedRoom,
                MessageType.REACTION,
                actor,
                sessionId != null ? sessionId : "anonymous",
                "#6366f1",
                payload.emoji().trim(),
                System.currentTimeMillis()
        );
        reactionEvent.setReactions(source.getReactions());

        messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + normalizedRoom, reactionEvent);
        metricsService.recordReactionEvent();
        metricsService.recordLatencyNanos(System.nanoTime() - startNs);
    }

    @MessageMapping("/session/rename")
    public void handleRename(@Payload Map<String, String> payload,
                             SimpMessageHeaderAccessor headerAccessor) {
        String sessionId = headerAccessor.getSessionId();
        if (sessionId == null || payload == null) {
            return;
        }
        Optional<SessionInfo> oldOpt = sessionRegistry.find(sessionId);
        if (oldOpt.isEmpty()) {
            return;
        }
        String oldName = oldOpt.get().displayName();
        String requested = payload.get("displayName");
        Optional<SessionInfo> updatedOpt = sessionRegistry.rename(sessionId, requested);
        if (updatedOpt.isEmpty()) {
            return;
        }
        SessionInfo updated = updatedOpt.get();
        if (oldName.equals(updated.displayName())) {
            return;
        }

        for (String roomId : updated.activeRooms()) {
            ChatMessage notice = new ChatMessage(
                    UUID.randomUUID().toString(),
                    roomId,
                    MessageType.RENAME,
                    updated.displayName(),
                    updated.sessionId(),
                    updated.avatarColor(),
                    oldName + " is now known as " + updated.displayName(),
                    System.currentTimeMillis()
            );
            roomRegistry.appendMessage(roomId, notice);
            messagingTemplate.convertAndSend(ROOM_TOPIC_PREFIX + roomId, notice);
            eventListener.broadcastPresence(roomId);
        }
    }

    /**
     * Direct session-scoped STOMP ping/pong echo used to benchmark live
     * sub-millisecond server dispatch vs end-to-end WebSocket RTT.
     */
    @MessageMapping("/ping")
    @SendToUser("/queue/pong")
    public PongResponse handlePing(@Payload PingRequest request,
                                   SimpMessageHeaderAccessor headerAccessor) {
        long startNs = System.nanoTime();
        String sessionId = headerAccessor.getSessionId();
        long receivedMs = System.currentTimeMillis();
        long seq = request != null ? request.seq() : 0L;
        long clientSent = request != null ? request.clientSentMs() : receivedMs;

        long elapsedNs = System.nanoTime() - startNs;
        metricsService.recordPing(elapsedNs);
        return new PongResponse(
                seq,
                clientSent,
                receivedMs,
                MetricsService.round2(elapsedNs / 1000.0),
                sessionId != null ? sessionId : "unknown"
        );
    }
}
