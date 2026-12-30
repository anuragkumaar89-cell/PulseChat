package com.anurag.pulsechat.model;

import java.util.Map;

/**
 * Real-time engine telemetry snapshot broadcast over /topic/metrics and served at /api/metrics.
 */
public record MetricsSnapshot(
        long timestamp,
        long uptimeSeconds,
        int activeSessions,
        long peakSessions,
        long totalConnections,
        long totalDisconnects,
        int activeRooms,
        long totalMessagesRouted,
        long totalTypingEvents,
        long totalReactions,
        long totalPings,
        double messagesPerSecond,
        LatencyStats dispatchLatency,
        Map<String, Integer> subscribersByRoom,
        long heapUsedBytes,
        long heapMaxBytes,
        String storageMode,
        boolean databaseIoEnabled
) {
}
