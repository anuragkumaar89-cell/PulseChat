package com.anurag.pulsechat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Strongly-typed runtime configuration for the PulseChat in-memory messaging engine.
 */
@ConfigurationProperties(prefix = "pulsechat")
public class PulseChatProperties {

    private List<String> allowedOriginPatterns = List.of("*");
    private int roomHistoryCapacity = 200;
    private int maxCustomRooms = 50;
    private int customRoomIdleTtlMinutes = 30;
    private int maxMessageLength = 2000;
    private long heartbeatIntervalMs = 10000L;
    private long metricsBroadcastIntervalMs = 2000L;
    private int latencySampleWindow = 2048;

    public List<String> getAllowedOriginPatterns() {
        return allowedOriginPatterns;
    }

    public void setAllowedOriginPatterns(List<String> allowedOriginPatterns) {
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    public int getRoomHistoryCapacity() {
        return roomHistoryCapacity;
    }

    public void setRoomHistoryCapacity(int roomHistoryCapacity) {
        this.roomHistoryCapacity = roomHistoryCapacity;
    }

    public int getMaxCustomRooms() {
        return maxCustomRooms;
    }

    public void setMaxCustomRooms(int maxCustomRooms) {
        this.maxCustomRooms = maxCustomRooms;
    }

    public int getCustomRoomIdleTtlMinutes() {
        return customRoomIdleTtlMinutes;
    }

    public void setCustomRoomIdleTtlMinutes(int customRoomIdleTtlMinutes) {
        this.customRoomIdleTtlMinutes = customRoomIdleTtlMinutes;
    }

    public int getMaxMessageLength() {
        return maxMessageLength;
    }

    public void setMaxMessageLength(int maxMessageLength) {
        this.maxMessageLength = maxMessageLength;
    }

    public long getHeartbeatIntervalMs() {
        return heartbeatIntervalMs;
    }

    public void setHeartbeatIntervalMs(long heartbeatIntervalMs) {
        this.heartbeatIntervalMs = heartbeatIntervalMs;
    }

    public long getMetricsBroadcastIntervalMs() {
        return metricsBroadcastIntervalMs;
    }

    public void setMetricsBroadcastIntervalMs(long metricsBroadcastIntervalMs) {
        this.metricsBroadcastIntervalMs = metricsBroadcastIntervalMs;
    }

    public int getLatencySampleWindow() {
        return latencySampleWindow;
    }

    public void setLatencySampleWindow(int latencySampleWindow) {
        this.latencySampleWindow = latencySampleWindow;
    }
}
