package com.anurag.pulsechat.service;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.model.LatencyStats;
import com.anurag.pulsechat.model.MetricsSnapshot;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free in-memory telemetry aggregator measuring broker dispatch latency
 * at nanosecond resolution (reported in microseconds) alongside throughput,
 * connection lifecycle counts, and JVM heap utilization.
 */
@Service
public class MetricsService {

    private final long startedAtMs = System.currentTimeMillis();
    private final LongAdder totalConnections = new LongAdder();
    private final LongAdder totalDisconnects = new LongAdder();
    private final AtomicLong peakSessions = new AtomicLong();
    private final LongAdder totalMessagesRouted = new LongAdder();
    private final LongAdder totalTypingEvents = new LongAdder();
    private final LongAdder totalReactions = new LongAdder();
    private final LongAdder totalPings = new LongAdder();

    // Sliding-window ring buffer for nanosecond dispatch timings (microsecond percentiles)
    private final long[] latencySamplesNanos;
    private final AtomicInteger writeIndex = new AtomicInteger();
    private final AtomicInteger filledCount = new AtomicInteger();
    private final AtomicLong lastLatencyNanos = new AtomicLong();

    // Rate calculation checkpoints
    private final AtomicLong lastRateCheckMs = new AtomicLong(System.currentTimeMillis());
    private final AtomicLong lastRateMessageCount = new AtomicLong();
    private volatile double lastMessagesPerSecond = 0.0;

    public MetricsService(PulseChatProperties properties) {
        int window = Math.max(64, properties.getLatencySampleWindow());
        this.latencySamplesNanos = new long[window];
    }

    public void recordConnection(int currentActiveSessions) {
        totalConnections.increment();
        peakSessions.accumulateAndGet(currentActiveSessions, Math::max);
    }

    public void recordDisconnect() {
        totalDisconnects.increment();
    }

    public void recordMessageRouted(long dispatchNanos) {
        totalMessagesRouted.increment();
        recordLatencyNanos(dispatchNanos);
    }

    public void recordTypingEvent() {
        totalTypingEvents.increment();
    }

    public void recordReactionEvent() {
        totalReactions.increment();
    }

    public void recordPing(long dispatchNanos) {
        totalPings.increment();
        recordLatencyNanos(dispatchNanos);
    }

    public void recordLatencyNanos(long nanos) {
        long safe = Math.max(0L, nanos);
        int idx = Math.floorMod(writeIndex.getAndIncrement(), latencySamplesNanos.length);
        latencySamplesNanos[idx] = safe;
        lastLatencyNanos.set(safe);

        int count = filledCount.get();
        while (count < latencySamplesNanos.length) {
            if (filledCount.compareAndSet(count, count + 1)) {
                break;
            }
            count = filledCount.get();
        }
    }

    public LatencyStats getLatencyStats() {
        int count = Math.min(filledCount.get(), latencySamplesNanos.length);
        if (count == 0) {
            return new LatencyStats(0, 0, 0, 0, 0, 0, 0, 0);
        }
        long[] copy = new long[count];
        System.arraycopy(latencySamplesNanos, 0, copy, 0, count);
        Arrays.sort(copy);

        long sum = 0L;
        for (long v : copy) {
            sum += v;
        }
        double avgMicros = round2((sum / (double) count) / 1000.0);
        return new LatencyStats(
                count,
                round2(copy[0] / 1000.0),
                avgMicros,
                round2(percentile(copy, 0.50) / 1000.0),
                round2(percentile(copy, 0.95) / 1000.0),
                round2(percentile(copy, 0.99) / 1000.0),
                round2(copy[count - 1] / 1000.0),
                round2(lastLatencyNanos.get() / 1000.0)
        );
    }

    public MetricsSnapshot buildSnapshot(int activeSessions,
                                         int activeRooms,
                                         Map<String, Integer> subscribersByRoom) {
        long now = System.currentTimeMillis();
        long currentTotal = totalMessagesRouted.sum();
        double rate = computeRate(now, currentTotal);

        Runtime rt = Runtime.getRuntime();
        long heapUsed = rt.totalMemory() - rt.freeMemory();
        long heapMax = rt.maxMemory();

        return new MetricsSnapshot(
                now,
                Math.max(0L, (now - startedAtMs) / 1000L),
                activeSessions,
                peakSessions.get(),
                totalConnections.sum(),
                totalDisconnects.sum(),
                activeRooms,
                currentTotal,
                totalTypingEvents.sum(),
                totalReactions.sum(),
                totalPings.sum(),
                round2(rate),
                getLatencyStats(),
                subscribersByRoom,
                heapUsed,
                heapMax,
                "IN_MEMORY_RING_BUFFER",
                false
        );
    }

    private double computeRate(long nowMs, long totalMessages) {
        long prevTime = lastRateCheckMs.get();
        long elapsedMs = nowMs - prevTime;
        if (elapsedMs >= 500L && lastRateCheckMs.compareAndSet(prevTime, nowMs)) {
            long prevCount = lastRateMessageCount.getAndSet(totalMessages);
            double r = ((totalMessages - prevCount) * 1000.0) / elapsedMs;
            lastMessagesPerSecond = Math.max(0.0, r);
        }
        return lastMessagesPerSecond;
    }

    private static long percentile(long[] sorted, double p) {
        int index = (int) Math.ceil(p * sorted.length) - 1;
        index = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[index];
    }

    public static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
