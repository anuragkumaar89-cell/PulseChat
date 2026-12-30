package com.anurag.pulsechat.controller;

import com.anurag.pulsechat.model.MetricsSnapshot;
import com.anurag.pulsechat.model.SessionInfo;
import com.anurag.pulsechat.service.MetricsService;
import com.anurag.pulsechat.service.RoomRegistry;
import com.anurag.pulsechat.service.SessionRegistry;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Exposes health, active ephemeral sessions, and real-time sub-millisecond
 * engine telemetry via REST and scheduled STOMP broadcasts (/topic/metrics).
 */
@RestController
@RequestMapping("/api")
public class MetricsApiController {

    private final MetricsService metricsService;
    private final SessionRegistry sessionRegistry;
    private final RoomRegistry roomRegistry;
    private final SimpMessagingTemplate messagingTemplate;

    public MetricsApiController(MetricsService metricsService,
                                SessionRegistry sessionRegistry,
                                RoomRegistry roomRegistry,
                                SimpMessagingTemplate messagingTemplate) {
        this.metricsService = metricsService;
        this.sessionRegistry = sessionRegistry;
        this.roomRegistry = roomRegistry;
        this.messagingTemplate = messagingTemplate;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "status", "UP",
                "engine", "PulseChat",
                "storage", "IN_MEMORY",
                "activeSessions", sessionRegistry.getActiveSessionCount(),
                "activeRooms", roomRegistry.getActiveRoomCount(),
                "timestamp", System.currentTimeMillis()
        );
    }

    @GetMapping("/metrics")
    public MetricsSnapshot metrics() {
        return currentSnapshot();
    }

    @GetMapping("/sessions")
    public List<SessionInfo> sessions() {
        return sessionRegistry.getAllSessions();
    }

    /**
     * Broadcasts live telemetry every 2 seconds only while clients are connected.
     */
    @Scheduled(fixedDelayString = "${pulsechat.metrics-broadcast-interval-ms:2000}")
    public void broadcastMetrics() {
        if (sessionRegistry.getActiveSessionCount() == 0) {
            return;
        }
        messagingTemplate.convertAndSend("/topic/metrics", currentSnapshot());
    }

    private MetricsSnapshot currentSnapshot() {
        return metricsService.buildSnapshot(
                sessionRegistry.getActiveSessionCount(),
                roomRegistry.getActiveRoomCount(),
                sessionRegistry.getSubscriberCountsByRoom()
        );
    }
}
