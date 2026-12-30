package com.anurag.pulsechat;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.model.SessionInfo;
import com.anurag.pulsechat.service.MetricsService;
import com.anurag.pulsechat.service.SessionRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SessionRegistryTest {

    private MetricsService metricsService;
    private SessionRegistry sessionRegistry;

    @BeforeEach
    void setUp() {
        metricsService = new MetricsService(new PulseChatProperties());
        sessionRegistry = new SessionRegistry(metricsService);
    }

    @Test
    void registerSubscribeRenameAndDisconnectLifecycle() {
        SessionInfo created = sessionRegistry.register(
                "sess-1001", "  Anurag  ", "#06b6d4", "native", "WSS", true, "8abc123-BOM", "1.2.3.4"
        );

        assertThat(created.displayName()).isEqualTo("Anurag");
        assertThat(created.avatarColor()).isEqualTo("#06b6d4");
        assertThat(created.transport()).isEqualTo("Native WS");
        assertThat(created.cloudflareProxied()).isTrue();
        assertThat(sessionRegistry.getActiveSessionCount()).isEqualTo(1);

        assertThat(sessionRegistry.subscribeRoom("sess-1001", "general")).isTrue();
        assertThat(sessionRegistry.subscribeRoom("sess-1001", "general")).isFalse();
        assertThat(sessionRegistry.subscribeRoom("sess-1001", "devops")).isTrue();
        assertThat(sessionRegistry.getRoomSubscriberCount("general")).isEqualTo(1);
        assertThat(sessionRegistry.getRoomSubscriberCount("devops")).isEqualTo(1);

        SessionInfo renamed = sessionRegistry.rename("sess-1001", "AnuragK").orElseThrow();
        assertThat(renamed.displayName()).isEqualTo("AnuragK");

        sessionRegistry.recordMessageSent("sess-1001");
        assertThat(sessionRegistry.find("sess-1001").orElseThrow().messageCount()).isEqualTo(1);

        // Unsubscribing from one room keeps the other intact
        assertThat(sessionRegistry.unsubscribeRoom("sess-1001", "devops")).isTrue();
        assertThat(sessionRegistry.getRoomSubscriberCount("devops")).isZero();
        assertThat(sessionRegistry.getRoomSubscriberCount("general")).isEqualTo(1);

        // Disconnect atomically removes session AND cleans up every room index
        SessionInfo removed = sessionRegistry.remove("sess-1001").orElseThrow();
        assertThat(removed.activeRooms()).containsExactly("general");
        assertThat(sessionRegistry.getActiveSessionCount()).isZero();
        assertThat(sessionRegistry.getRoomSubscriberCount("general")).isZero();
        assertThat(sessionRegistry.getSubscriberCountsByRoom()).isEmpty();
    }

    @Test
    void sanitizesUnsafeDisplayNamesAndInvalidColors() {
        SessionInfo s = sessionRegistry.register(
                "sess-xy99", "<script>alert(1)</script>", "not-a-color", "sockjs", "WS", false, null, "127.0.0.1"
        );
        assertThat(s.displayName()).doesNotContain("<", ">");
        assertThat(s.avatarColor()).isEqualTo("#6366f1");
        assertThat(s.transport()).isEqualTo("SockJS");
    }

    @Test
    void concurrentSessionChurnLeavesZeroDanglingState() throws InterruptedException {
        int threads = 8;
        int perThread = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            final int tid = t;
            pool.submit(() -> {
                try {
                    for (int i = 0; i < perThread; i++) {
                        String sid = "t" + tid + "-s" + i;
                        sessionRegistry.register(sid, "User" + sid, "#6366f1", "native", "WS", false, null, "10.0.0.1");
                        sessionRegistry.subscribeRoom(sid, "general");
                        sessionRegistry.subscribeRoom(sid, "engineering");
                        sessionRegistry.recordMessageSent(sid);
                        sessionRegistry.remove(sid);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();

        assertThat(sessionRegistry.getActiveSessionCount()).isZero();
        assertThat(sessionRegistry.getSubscriberCountsByRoom()).isEmpty();
        var snap = metricsService.buildSnapshot(0, 4, sessionRegistry.getSubscriberCountsByRoom());
        assertThat(snap.totalConnections()).isEqualTo((long) threads * perThread);
        assertThat(snap.totalDisconnects()).isEqualTo((long) threads * perThread);
    }

    @Test
    void roomMembersSortedCaseInsensitively() {
        sessionRegistry.register("s1", "zoe", "#6366f1", "native", "WS", false, null, "127.0.0.1");
        sessionRegistry.register("s2", "Alice", "#06b6d4", "native", "WS", false, null, "127.0.0.1");
        sessionRegistry.register("s3", "bob", "#10b981", "native", "WS", false, null, "127.0.0.1");
        List.of("s1", "s2", "s3").forEach(id -> sessionRegistry.subscribeRoom(id, "general"));

        List<String> names = new ArrayList<>(sessionRegistry.getRoomMembers("general")
                .stream().map(SessionInfo::displayName).toList());
        assertThat(names).containsExactly("Alice", "bob", "zoe");
    }
}
