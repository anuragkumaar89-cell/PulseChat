package com.anurag.pulsechat.model;

import java.util.List;

/**
 * Broadcast snapshot of online ephemeral sessions subscribed to a room topic.
 */
public record PresenceEvent(
        String roomId,
        int subscriberCount,
        List<SessionInfo> members,
        long timestamp
) {
}
