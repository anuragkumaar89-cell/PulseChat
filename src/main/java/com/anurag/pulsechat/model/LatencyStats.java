package com.anurag.pulsechat.model;

/**
 * Lock-free sliding-window summary of in-memory broker dispatch latency in microseconds.
 */
public record LatencyStats(
        int sampleCount,
        double minMicros,
        double avgMicros,
        double p50Micros,
        double p95Micros,
        double p99Micros,
        double maxMicros,
        double lastMicros
) {
}
