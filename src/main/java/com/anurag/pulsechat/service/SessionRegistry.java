package com.anurag.pulsechat.service;

import com.anurag.pulsechat.model.SessionInfo;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe ephemeral session lifecycle registry backed purely by in-memory
 * concurrent structures (zero database I/O). Tracks active WebSocket sessions,
 * display names, Cloudflare/proxy metadata, and per-room topic subscriptions.
 */
@Service
public class SessionRegistry {

    private static final String DEFAULT_AVATAR_COLOR = "#6366f1";
    private static final Set<String> PALETTE = Set.of(
            "#6366f1", "#06b6d4", "#10b981", "#f59e0b",
            "#ef4444", "#ec4899", "#8b5cf6", "#14b8a6",
            "#f97316", "#3b82f6"
    );

    private final ConcurrentHashMap<String, MutableSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> roomSubscribers = new ConcurrentHashMap<>();
    private final MetricsService metricsService;

    public SessionRegistry(MetricsService metricsService) {
        this.metricsService = metricsService;
    }

    public SessionInfo register(String sessionId,
                                String displayName,
                                String avatarColor,
                                String transport,
                                String protocol,
                                boolean cloudflareProxied,
                                String cfRay,
                                String remoteAddress) {
        long now = System.currentTimeMillis();
        String safeName = sanitizeDisplayName(displayName, sessionId);
        String safeColor = sanitizeColor(avatarColor);
        String safeTransport = (transport != null && transport.equalsIgnoreCase("sockjs")) ? "SockJS" : "Native WS";

        MutableSession created = new MutableSession(
                sessionId, safeName, safeColor, safeTransport,
                protocol != null ? protocol : "WS",
                cloudflareProxied, cfRay,
                remoteAddress != null ? remoteAddress : "unknown",
                now
        );

        MutableSession previous = sessions.put(sessionId, created);
        if (previous == null) {
            metricsService.recordConnection(sessions.size());
        }
        return created.snapshot();
    }

    public Optional<SessionInfo> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        MutableSession s = sessions.get(sessionId);
        return s == null ? Optional.empty() : Optional.of(s.snapshot());
    }

    public Optional<SessionInfo> rename(String sessionId, String newDisplayName) {
        MutableSession s = sessions.get(sessionId);
        if (s == null) {
            return Optional.empty();
        }
        String safe = sanitizeDisplayName(newDisplayName, sessionId);
        s.displayName = safe;
        s.lastActivityAt = System.currentTimeMillis();
        return Optional.of(s.snapshot());
    }

    public void recordMessageSent(String sessionId) {
        MutableSession s = sessions.get(sessionId);
        if (s != null) {
            s.messageCount.incrementAndGet();
            s.lastActivityAt = System.currentTimeMillis();
        }
    }

    public void touch(String sessionId) {
        MutableSession s = sessions.get(sessionId);
        if (s != null) {
            s.lastActivityAt = System.currentTimeMillis();
        }
    }

    /**
     * Subscribes an active session to a room topic. Returns true if this is a new membership.
     */
    public boolean subscribeRoom(String sessionId, String roomId) {
        MutableSession s = sessions.get(sessionId);
        if (s == null || roomId == null || roomId.isBlank()) {
            return false;
        }
        boolean added = s.activeRooms.add(roomId);
        roomSubscribers.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
        s.lastActivityAt = System.currentTimeMillis();
        return added;
    }

    /**
     * Removes a session's subscription from a specific room topic.
     */
    public boolean unsubscribeRoom(String sessionId, String roomId) {
        boolean removed = false;
        MutableSession s = sessions.get(sessionId);
        if (s != null && roomId != null) {
            removed = s.activeRooms.remove(roomId);
            s.lastActivityAt = System.currentTimeMillis();
        }
        if (roomId != null) {
            Set<String> subs = roomSubscribers.get(roomId);
            if (subs != null) {
                boolean subRemoved = subs.remove(sessionId);
                removed = removed || subRemoved;
                if (subs.isEmpty()) {
                    roomSubscribers.remove(roomId, subs);
                }
            }
        }
        return removed;
    }

    /**
     * Atomically tears down a disconnected session and cleans up every room subscription
     * so disconnected users never leave dangling references in memory.
     */
    public Optional<SessionInfo> remove(String sessionId) {
        MutableSession removed = sessions.remove(sessionId);
        if (removed == null) {
            return Optional.empty();
        }
        for (String roomId : new ArrayList<>(removed.activeRooms)) {
            Set<String> subs = roomSubscribers.get(roomId);
            if (subs != null) {
                subs.remove(sessionId);
                if (subs.isEmpty()) {
                    roomSubscribers.remove(roomId, subs);
                }
            }
        }
        metricsService.recordDisconnect();
        return Optional.of(removed.snapshot());
    }

    public int getActiveSessionCount() {
        return sessions.size();
    }

    public int getRoomSubscriberCount(String roomId) {
        Set<String> subs = roomSubscribers.get(roomId);
        return subs == null ? 0 : subs.size();
    }

    public Map<String, Integer> getSubscriberCountsByRoom() {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        roomSubscribers.forEach((room, subs) -> {
            if (!subs.isEmpty()) {
                counts.put(room, subs.size());
            }
        });
        return counts;
    }

    public List<SessionInfo> getRoomMembers(String roomId) {
        Set<String> subs = roomSubscribers.get(roomId);
        if (subs == null || subs.isEmpty()) {
            return List.of();
        }
        List<SessionInfo> result = new ArrayList<>(subs.size());
        for (String sid : subs) {
            MutableSession s = sessions.get(sid);
            if (s != null) {
                result.add(s.snapshot());
            }
        }
        result.sort(Comparator.comparing(SessionInfo::displayName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public List<SessionInfo> getAllSessions() {
        List<SessionInfo> list = new ArrayList<>(sessions.size());
        for (MutableSession s : sessions.values()) {
            list.add(s.snapshot());
        }
        list.sort(Comparator.comparingLong(SessionInfo::connectedAt));
        return list;
    }

    public static String sanitizeDisplayName(String raw, String fallbackSeed) {
        if (raw == null) {
            return fallbackName(fallbackSeed);
        }
        // Strip control characters and collapse whitespace
        String cleaned = raw.replaceAll("[\\p{Cntrl}<>]", "").trim().replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            return fallbackName(fallbackSeed);
        }
        if (cleaned.length() > 24) {
            cleaned = cleaned.substring(0, 24).trim();
        }
        return cleaned;
    }

    private static String fallbackName(String seed) {
        String suffix = (seed != null && seed.length() >= 4)
                ? seed.substring(seed.length() - 4).toUpperCase()
                : "GUEST";
        return "Pulse-" + suffix;
    }

    private static String sanitizeColor(String color) {
        if (color != null && PALETTE.contains(color.toLowerCase())) {
            return color.toLowerCase();
        }
        return DEFAULT_AVATAR_COLOR;
    }

    private static final class MutableSession {
        final String sessionId;
        volatile String displayName;
        final String avatarColor;
        final String transport;
        final String protocol;
        final boolean cloudflareProxied;
        final String cfRay;
        final String remoteAddress;
        final long connectedAt;
        volatile long lastActivityAt;
        final AtomicLong messageCount = new AtomicLong();
        final Set<String> activeRooms = ConcurrentHashMap.newKeySet();

        MutableSession(String sessionId,
                       String displayName,
                       String avatarColor,
                       String transport,
                       String protocol,
                       boolean cloudflareProxied,
                       String cfRay,
                       String remoteAddress,
                       long connectedAt) {
            this.sessionId = sessionId;
            this.displayName = displayName;
            this.avatarColor = avatarColor;
            this.transport = transport;
            this.protocol = protocol;
            this.cloudflareProxied = cloudflareProxied;
            this.cfRay = cfRay;
            this.remoteAddress = remoteAddress;
            this.connectedAt = connectedAt;
            this.lastActivityAt = connectedAt;
        }

        SessionInfo snapshot() {
            Set<String> sortedRooms = Collections.unmodifiableSet(new TreeSet<>(activeRooms));
            return new SessionInfo(
                    sessionId,
                    displayName,
                    avatarColor,
                    transport,
                    protocol,
                    cloudflareProxied,
                    cfRay,
                    remoteAddress,
                    connectedAt,
                    lastActivityAt,
                    messageCount.get(),
                    sortedRooms
            );
        }
    }
}
