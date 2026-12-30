package com.anurag.pulsechat;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.MessageType;
import com.anurag.pulsechat.model.RoomInfo;
import com.anurag.pulsechat.service.MetricsService;
import com.anurag.pulsechat.service.RoomRegistry;
import com.anurag.pulsechat.service.SessionRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoomRegistryTest {

    private RoomRegistry roomRegistry;

    @BeforeEach
    void setUp() {
        PulseChatProperties props = new PulseChatProperties();
        props.setRoomHistoryCapacity(5);
        props.setMaxCustomRooms(2);
        MetricsService metrics = new MetricsService(props);
        SessionRegistry sessions = new SessionRegistry(metrics);
        roomRegistry = new RoomRegistry(props, sessions);
    }

    @Test
    void seedsDefaultRooms() {
        List<String> ids = roomRegistry.listRooms().stream().map(RoomInfo::id).toList();
        assertThat(ids).containsExactlyInAnyOrder("general", "engineering", "devops", "random");
    }

    @Test
    void boundedRingBufferEvictsOldestMessages() {
        for (int i = 1; i <= 9; i++) {
            roomRegistry.appendMessage("engineering", new ChatMessage(
                    "msg-" + i, "engineering", MessageType.CHAT, "Alice", "s1", "#6366f1", "hello " + i, i
            ));
        }

        List<ChatMessage> history = roomRegistry.getRecentHistory("engineering");
        assertThat(history).hasSize(5);
        assertThat(history.stream().map(ChatMessage::getId))
                .containsExactly("msg-5", "msg-6", "msg-7", "msg-8", "msg-9");
        assertThat(roomRegistry.findMessage("engineering", "msg-1")).isEmpty();
        assertThat(roomRegistry.findMessage("engineering", "msg-9")).isPresent();
    }

    @Test
    void customRoomCreationEnforcesSlugDuplicateAndMaxLimit() {
        RoomInfo first = roomRegistry.createCustomRoom("Latency Lab!", "Benchmarking room", "zap");
        assertThat(first.id()).isEqualTo("latency-lab");
        assertThat(first.defaultRoom()).isFalse();

        assertThatThrownBy(() -> roomRegistry.createCustomRoom("latency lab", "dup", null))
                .isInstanceOf(IllegalStateException.class);

        roomRegistry.createCustomRoom("Bench Two", null, null);
        assertThatThrownBy(() -> roomRegistry.createCustomRoom("Bench Three", null, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void toggleReactionAddsAndRemovesAtomically() {
        roomRegistry.appendMessage("random", new ChatMessage(
                "r-1", "random", MessageType.CHAT, "Alice", "s1", "#6366f1", "Sub-ms!", 100L
        ));

        ChatMessage added = roomRegistry.toggleReaction("random", "r-1", "🚀", "Bob").orElseThrow();
        assertThat(added.getReactions().get("🚀")).containsExactly("Bob");

        ChatMessage addedAgain = roomRegistry.toggleReaction("random", "r-1", "🚀", "Carol").orElseThrow();
        assertThat(addedAgain.getReactions().get("🚀")).containsExactlyInAnyOrder("Bob", "Carol");

        ChatMessage removedBob = roomRegistry.toggleReaction("random", "r-1", "🚀", "Bob").orElseThrow();
        assertThat(removedBob.getReactions().get("🚀")).containsExactly("Carol");

        ChatMessage removedAll = roomRegistry.toggleReaction("random", "r-1", "🚀", "Carol").orElseThrow();
        assertThat(removedAll.getReactions()).doesNotContainKey("🚀");
    }
}
