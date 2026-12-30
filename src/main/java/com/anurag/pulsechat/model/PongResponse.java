package com.anurag.pulsechat.model;

/**
 * Server reply to a client latency probe, reporting both wall-clock receipt time
 * and nanosecond-precision server dispatch duration.
 */
public record PongResponse(
        long seq,
        long clientSentMs,
        long serverReceivedMs,
        double serverDispatchMicros,
        String sessionId
) {
}
