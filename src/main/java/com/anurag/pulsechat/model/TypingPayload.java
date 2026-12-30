package com.anurag.pulsechat.model;

/**
 * Ephemeral typing indicator broadcast per room (never buffered in room history).
 */
public record TypingPayload(
        String roomId,
        String sender,
        String sessionId,
        boolean typing
) {
}
