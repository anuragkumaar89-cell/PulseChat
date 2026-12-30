package com.anurag.pulsechat.model;

/**
 * Payload for toggling an emoji reaction on a buffered in-memory message.
 */
public record ReactionPayload(
        String messageId,
        String emoji,
        String roomId
) {
}
