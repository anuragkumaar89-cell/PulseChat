package com.anurag.pulsechat.model;

/**
 * Public metadata snapshot for a pub/sub chat room.
 */
public record RoomInfo(
        String id,
        String name,
        String description,
        String icon,
        boolean defaultRoom,
        int subscriberCount,
        int bufferedMessages,
        long totalMessages,
        long createdAt,
        long lastActivityAt
) {
}
