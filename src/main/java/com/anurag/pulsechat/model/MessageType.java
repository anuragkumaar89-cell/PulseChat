package com.anurag.pulsechat.model;

/**
 * Discriminator for real-time STOMP broadcast payloads routed through PulseChat topics.
 */
public enum MessageType {
    CHAT,
    JOIN,
    LEAVE,
    SYSTEM,
    REACTION,
    RENAME
}
