package com.anurag.pulsechat.model;

/**
 * Client-initiated STOMP latency probe payload.
 */
public record PingRequest(
        long seq,
        long clientSentMs
) {
}
