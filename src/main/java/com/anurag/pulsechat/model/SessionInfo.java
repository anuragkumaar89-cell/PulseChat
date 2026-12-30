package com.anurag.pulsechat.model;

import java.util.Set;

/**
 * Public view of an ephemeral connected WebSocket session.
 */
public record SessionInfo(
        String sessionId,
        String displayName,
        String avatarColor,
        String transport,
        String protocol,
        boolean cloudflareProxied,
        String cfRay,
        String remoteAddress,
        long connectedAt,
        long lastActivityAt,
        long messageCount,
        Set<String> activeRooms
) {
}
