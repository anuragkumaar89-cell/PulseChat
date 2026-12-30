package com.anurag.pulsechat.model;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Represents a broadcast message flowing through an in-memory pub/sub topic.
 * Includes optional reply threading, emoji reaction sets, and server-measured
 * dispatch latency in microseconds for sub-millisecond observability.
 */
public class ChatMessage {

    private String id;
    private String roomId;
    private MessageType type;
    private String sender;
    private String senderSessionId;
    private String avatarColor;
    private String content;
    private long timestamp;
    private String replyToId;
    private String replyToSender;
    private String replyToPreview;
    private Double serverDispatchMicros;
    private Map<String, Set<String>> reactions = new ConcurrentHashMap<>();

    public ChatMessage() {
    }

    public ChatMessage(String id,
                       String roomId,
                       MessageType type,
                       String sender,
                       String senderSessionId,
                       String avatarColor,
                       String content,
                       long timestamp) {
        this.id = id;
        this.roomId = roomId;
        this.type = type;
        this.sender = sender;
        this.senderSessionId = senderSessionId;
        this.avatarColor = avatarColor;
        this.content = content;
        this.timestamp = timestamp;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public MessageType getType() {
        return type;
    }

    public void setType(MessageType type) {
        this.type = type;
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public String getSenderSessionId() {
        return senderSessionId;
    }

    public void setSenderSessionId(String senderSessionId) {
        this.senderSessionId = senderSessionId;
    }

    public String getAvatarColor() {
        return avatarColor;
    }

    public void setAvatarColor(String avatarColor) {
        this.avatarColor = avatarColor;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public String getReplyToId() {
        return replyToId;
    }

    public void setReplyToId(String replyToId) {
        this.replyToId = replyToId;
    }

    public String getReplyToSender() {
        return replyToSender;
    }

    public void setReplyToSender(String replyToSender) {
        this.replyToSender = replyToSender;
    }

    public String getReplyToPreview() {
        return replyToPreview;
    }

    public void setReplyToPreview(String replyToPreview) {
        this.replyToPreview = replyToPreview;
    }

    public Double getServerDispatchMicros() {
        return serverDispatchMicros;
    }

    public void setServerDispatchMicros(Double serverDispatchMicros) {
        this.serverDispatchMicros = serverDispatchMicros;
    }

    public Map<String, Set<String>> getReactions() {
        return reactions;
    }

    public void setReactions(Map<String, Set<String>> reactions) {
        this.reactions = reactions != null ? reactions : new ConcurrentHashMap<>();
    }
}
