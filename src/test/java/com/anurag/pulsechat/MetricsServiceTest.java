package com.anurag.pulsechat;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.model.LatencyStats;
import com.anurag.pulsechat.model.MetricsSnapshot;
import com.anurag.pulsechat.service.MetricsService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsServiceTest {

    @Test
    void emptyStatsReturnZerosSafely() {
        MetricsService metrics = new MetricsService(new PulseChatProperties());
        LatencyStats stats = metrics.getLatencyStats();

        assertThat(stats.sampleCount()).isZero();
        assertThat(stats.avgMicros()).isZero();
        assertThat(stats.p99Micros()).isZero();
    }

    @Test
    void computesAccurateMicrosecondPercentilesAndSnapshot() {
        PulseChatProperties props = new PulseChatProperties();
        props.setLatencySampleWindow(128);
        MetricsService metrics = new MetricsService(props);

        // Record 100 samples: 10µs .. 1000µs (10_000ns .. 1_000_000ns)
        for (int i = 1; i <= 100; i++) {
            metrics.recordMessageRouted(i * 10_000L);
        }

        LatencyStats stats = metrics.getLatencyStats();
        assertThat(stats.sampleCount()).isEqualTo(100);
        assertThat(stats.minMicros()).isEqualTo(10.0);
        assertThat(stats.p50Micros()).isEqualTo(500.0);
        assertThat(stats.p95Micros()).isEqualTo(950.0);
        assertThat(stats.p99Micros()).isEqualTo(990.0);
        assertThat(stats.maxMicros()).isEqualTo(1000.0);
        assertThat(stats.avgMicros()).isEqualTo(505.0);

        metrics.recordConnection(3);
        MetricsSnapshot snap = metrics.buildSnapshot(3, 4, Map.of("general", 3));
        assertThat(snap.storageMode()).isEqualTo("IN_MEMORY_RING_BUFFER");
        assertThat(snap.databaseIoEnabled()).isFalse();
        assertThat(snap.totalMessagesRouted()).isEqualTo(100);
        assertThat(snap.peakSessions()).isEqualTo(3);
        assertThat(snap.heapMaxBytes()).isGreaterThan(0);
    }
}
