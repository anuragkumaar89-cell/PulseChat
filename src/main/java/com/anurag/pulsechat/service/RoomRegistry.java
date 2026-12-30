package com.anurag.pulsechat.service;

import com.anurag.pulsechat.config.PulseChatProperties;
import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.MessageType;
import com.anurag.pulsechat.model.RoomInfo;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory pub/sub room registry and bounded ring-buffer message store.
 * Avoids all persistent database I/O while providing instant recent-message
 * context to newly joined tabs and strict O(rooms * capacity) memory bounds.
 */
@Service
public class RoomRegistry {

    private final ConcurrentHashMap<String, RoomBucket> rooms = new ConcurrentHashMap<>();
    private final PulseChatProperties properties;
    private final SessionRegistry sessionRegistry;

    public RoomRegistry(PulseChatProperties properties, SessionRegistry sessionRegistry) {
        this.properties = properties;
        this.sessionRegistry = sessionRegistry;
        seedDefaultRooms();
    }

    private void seedDefaultRooms() {
        createInternal("general", "general", "Open full-duplex broadcast lobby for all connected sessions", "hash", true);
        createInternal("engineering", "engineering", "Backend systems, Spring Boot, WebSockets, and low-latency architecture", "cpu", true);
        createInternal("devops", "devops", "Cloudflare Tunnels, WSS edge TLS, AWS EC2, Docker, and CI/CD pipelines", "shield", true);
        createInternal("random", "random", "Quick pings, latency benchmarks, and casual hallway chat", "sparkles", true);

        // Seed a single lightweight welcome system event in #general so fresh viewers see context immediately
        appendMessage("general", new ChatMessage(
                UUID.randomUUID().toString(),
                "general",
                MessageType.SYSTEM,
                "PulseChat Engine",
                "system",
                "#06b6d4",
                "In-memory STOMP/SockJS broker online — zero DB I/O active. Open a second tab to test real-time full-duplex messaging.",
                System.currentTimeMillis()
        ));
    }

    private RoomBucket createInternal(String id, String name, String description, String icon, boolean defaultRoom) {
        long now = System.currentTimeMillis();
        RoomBucket bucket = new RoomBucket(id, name, description, icon, defaultRoom, now);
        rooms.put(id, bucket);
        return bucket;
    }

    public List<RoomInfo> listRooms() {
        List<RoomInfo> list = new ArrayList<>(rooms.size());
        for (RoomBucket bucket : rooms.values()) {
            list.add(toRoomInfo(bucket));
        }
        list.sort(Comparator
                .comparing(RoomInfo::defaultRoom).reversed()
                .thenComparing(RoomInfo::name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    public Optional<RoomInfo> getRoom(String roomId) {
        RoomBucket bucket = rooms.get(normalizeRoomId(roomId));
        return bucket == null ? Optional.empty() : Optional.of(toRoomInfo(bucket));
    }

    public boolean exists(String roomId) {
        return roomId != null && rooms.containsKey(normalizeRoomId(roomId));
    }

    public RoomInfo createCustomRoom(String rawName, String description, String icon) {
        String id = slugify(rawName);
        if (id.length() < 2) {
            throw new IllegalArgumentException("Room name must contain at least 2 alphanumeric characters");
        }
        if (rooms.containsKey(id)) {
            throw new IllegalStateException("Room '#" + id + "' already exists");
        }
        long customCount = rooms.values().stream().filter(r -> !r.defaultRoom).count();
        if (customCount >= properties.getMaxCustomRooms()) {
            throw new IllegalStateException("Maximum number of ephemeral rooms (" + properties.getMaxCustomRooms() + ") reached");
        }

        String safeDesc = (description == null || description.isBlank())
                ? "Ephemeral in-memory pub/sub channel"
                : description.replaceAll("[\\p{Cntrl}]", "").trim();
        String safeIcon = (icon == null || icon.isBlank()) ? "hash" : icon.trim();

        RoomBucket bucket = createInternal(id, id, safeDesc, safeIcon, false);
        appendMessage(id, new ChatMessage(
                UUID.randomUUID().toString(),
                id,
                MessageType.SYSTEM,
                "PulseChat Engine",
                "system",
                "#06b6d4",
                "Created ephemeral topic /topic/rooms/" + id + " (auto-reclaims after "
                        + properties.getCustomRoomIdleTtlMinutes() + " min idle with 0 subscribers).",
                System.currentTimeMillis()
        ));
        return toRoomInfo(bucket);
    }

    /**
     * Appends a message to the room's bounded in-memory ring buffer.
     * Oldest entries are evicted automatically once capacity is exceeded.
     */
    public void appendMessage(String roomId, ChatMessage message) {
        String normalized = normalizeRoomId(roomId);
        RoomBucket bucket = rooms.get(normalized);
        if (bucket == null) {
            return;
        }
        bucket.buffer.addLast(message);
        bucket.messageIndex.put(message.getId(), message);
        int size = bucket.bufferSize.incrementAndGet();

        int capacity = properties.getRoomHistoryCapacity();
        while (size > capacity) {
            ChatMessage evicted = bucket.buffer.pollFirst();
            if (evicted == null) {
                break;
            }
            bucket.messageIndex.remove(evicted.getId(), evicted);
            size = bucket.bufferSize.decrementAndGet();
        }
        if (message.getType() == MessageType.CHAT) {
            bucket.totalMessages.incrementAndGet();
        }
        bucket.lastActivityAt = System.currentTimeMillis();
    }

    public List<ChatMessage> getRecentHistory(String roomId) {
        RoomBucket bucket = rooms.get(normalizeRoomId(roomId));
        if (bucket == null) {
            return List.of();
        }
        return new ArrayList<>(bucket.buffer);
    }

    public Optional<ChatMessage> findMessage(String roomId, String messageId) {
        RoomBucket bucket = rooms.get(normalizeRoomId(roomId));
        if (bucket == null || messageId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(bucket.messageIndex.get(messageId));
    }

    /**
     * Toggles a user's reaction emoji on a buffered message atomically.
     * Returns the updated message if found in memory.
     */
    public Optional<ChatMessage> toggleReaction(String roomId, String messageId, String emoji, String actorName) {
        if (emoji == null || emoji.isBlank() || emoji.length() > 12) {
            return Optional.empty();
        }
        RoomBucket bucket = rooms.get(normalizeRoomId(roomId));
        if (bucket == null) {
            return Optional.empty();
        }
        ChatMessage message = bucket.messageIndex.get(messageId);
        if (message == null) {
            return Optional.empty();
        }
        Map<String, Set<String>> reactions = message.getReactions();
        Set<String> actors = reactions.computeIfAbsent(emoji.trim(), k -> ConcurrentHashMap.newKeySet());
        if (!actors.add(actorName)) {
            actors.remove(actorName);
            if (actors.isEmpty()) {
                reactions.remove(emoji.trim(), actors);
            }
        }
        bucket.lastActivityAt = System.currentTimeMillis();
        return Optional.of(message);
    }

    public int getActiveRoomCount() {
        return rooms.size();
    }

    /**
     * Periodically reclaims empty custom ephemeral rooms that exceeded their idle TTL.
     */
    @Scheduled(fixedDelay = 60_000L)
    public void evictIdleCustomRooms() {
        long ttlMs = properties.getCustomRoomIdleTtlMinutes() * 60_000L;
        long now = System.currentTimeMillis();
        rooms.entrySet().removeIf(entry -> {
            RoomBucket bucket = entry.getValue();
            if (bucket.defaultRoom) {
                return false;
            }
            int subs = sessionRegistry.getRoomSubscriberCount(bucket.id);
            return subs == 0 && (now - bucket.lastActivityAt) > ttlMs;
        });
    }

    public static String normalizeRoomId(String roomId) {
        if (roomId == null) {
            return "general";
        }
        return roomId.trim().toLowerCase(Locale.ROOT);
    }

    public static String slugify(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    private RoomInfo toRoomInfo(RoomBucket bucket) {
        return new RoomInfo(
                bucket.id,
                bucket.name,
                bucket.description,
                bucket.icon,
                bucket.defaultRoom,
                sessionRegistry.getRoomSubscriberCount(bucket.id),
                Math.max(0, bucket.bufferSize.get()),
                bucket.totalMessages.get(),
                bucket.createdAt,
                bucket.lastActivityAt
        );
    }

    private static final class RoomBucket {
        final String id;
        final String name;
        final String description;
        final String icon;
        final boolean defaultRoom;
        final long createdAt;
        volatile long lastActivityAt;
        final Deque<ChatMessage> buffer = new ConcurrentLinkedDeque<>();
        final ConcurrentHashMap<String, ChatMessage> messageIndex = new ConcurrentHashMap<>();
        final AtomicInteger bufferSize = new AtomicInteger();
        final AtomicLong totalMessages = new AtomicLong();

        RoomBucket(String id, String name, String description, String icon, boolean defaultRoom, long createdAt) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.icon = icon;
            this.defaultRoom = defaultRoom;
            this.createdAt = createdAt;
            this.lastActivityAt = createdAt;
        }
    }
}
