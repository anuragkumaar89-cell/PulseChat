package com.anurag.pulsechat.controller;

import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.CreateRoomRequest;
import com.anurag.pulsechat.model.PresenceEvent;
import com.anurag.pulsechat.model.RoomInfo;
import com.anurag.pulsechat.service.RoomRegistry;
import com.anurag.pulsechat.service.SessionRegistry;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Lightweight REST API for initial room discovery, bounded in-memory history
 * hydration, presence snapshots, and dynamic ephemeral room creation.
 */
@RestController
@RequestMapping("/api/rooms")
public class RoomApiController {

    private final RoomRegistry roomRegistry;
    private final SessionRegistry sessionRegistry;
    private final SimpMessagingTemplate messagingTemplate;

    public RoomApiController(RoomRegistry roomRegistry,
                             SessionRegistry sessionRegistry,
                             SimpMessagingTemplate messagingTemplate) {
        this.roomRegistry = roomRegistry;
        this.sessionRegistry = sessionRegistry;
        this.messagingTemplate = messagingTemplate;
    }

    @GetMapping
    public List<RoomInfo> listRooms() {
        return roomRegistry.listRooms();
    }

    @GetMapping("/{roomId}/history")
    public ResponseEntity<List<ChatMessage>> getHistory(@PathVariable String roomId) {
        if (!roomRegistry.exists(roomId)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(roomRegistry.getRecentHistory(roomId));
    }

    @GetMapping("/{roomId}/presence")
    public ResponseEntity<PresenceEvent> getPresence(@PathVariable String roomId) {
        String normalized = RoomRegistry.normalizeRoomId(roomId);
        if (!roomRegistry.exists(normalized)) {
            return ResponseEntity.notFound().build();
        }
        var members = sessionRegistry.getRoomMembers(normalized);
        return ResponseEntity.ok(new PresenceEvent(
                normalized,
                members.size(),
                members,
                System.currentTimeMillis()
        ));
    }

    @PostMapping
    public ResponseEntity<RoomInfo> createRoom(@Valid @RequestBody CreateRoomRequest request) {
        RoomInfo created = roomRegistry.createCustomRoom(
                request.name(),
                request.description(),
                request.icon()
        );
        // Notify all connected tabs in real time so the new pub/sub channel appears instantly
        messagingTemplate.convertAndSend("/topic/rooms", roomRegistry.listRooms());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }
}
