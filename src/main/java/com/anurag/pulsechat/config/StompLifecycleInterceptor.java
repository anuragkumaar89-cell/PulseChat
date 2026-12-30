package com.anurag.pulsechat.config;

import com.anurag.pulsechat.service.SessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Map;

/**
 * Intercepts inbound STOMP frames to assign a lightweight ephemeral Principal
 * (enabling /user/queue direct replies without a database or login flow) and
 * register session metadata captured during the HTTP upgrade handshake.
 */
@Component
public class StompLifecycleInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompLifecycleInterceptor.class);

    public static final String HEADER_DISPLAY_NAME = "X-Display-Name";
    public static final String HEADER_AVATAR_COLOR = "X-Avatar-Color";
    public static final String HEADER_TRANSPORT = "X-Client-Transport";

    private final SessionRegistry sessionRegistry;

    public StompLifecycleInterceptor(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        String sessionId = accessor.getSessionId();
        if (sessionId == null) {
            return message;
        }

        if (accessor.getCommand() == StompCommand.CONNECT) {
            // Assign an ephemeral session-scoped Principal so @SendToUser routes to this exact tab
            if (accessor.getUser() == null) {
                accessor.setUser(new SessionPrincipal(sessionId));
            }

            Map<String, Object> attrs = accessor.getSessionAttributes();
            String remoteAddress = attrs != null ? str(attrs.get(WebSocketConfig.ATTR_REMOTE_ADDRESS)) : "unknown";
            String protocol = attrs != null ? str(attrs.get(WebSocketConfig.ATTR_PROTOCOL)) : "WS";
            boolean cfProxied = attrs != null && Boolean.TRUE.equals(attrs.get(WebSocketConfig.ATTR_CF_PROXIED));
            String cfRay = attrs != null ? str(attrs.get(WebSocketConfig.ATTR_CF_RAY)) : null;
            String transportHint = attrs != null ? str(attrs.get(WebSocketConfig.ATTR_TRANSPORT_HINT)) : "native";

            String displayName = accessor.getFirstNativeHeader(HEADER_DISPLAY_NAME);
            String avatarColor = accessor.getFirstNativeHeader(HEADER_AVATAR_COLOR);
            String headerTransport = accessor.getFirstNativeHeader(HEADER_TRANSPORT);
            String resolvedTransport = (headerTransport != null && !headerTransport.isBlank())
                    ? headerTransport
                    : transportHint;

            var registered = sessionRegistry.register(
                    sessionId,
                    displayName,
                    avatarColor,
                    resolvedTransport,
                    protocol,
                    cfProxied,
                    cfRay,
                    remoteAddress
            );

            log.info("STOMP CONNECT session={} user='{}' transport={} proto={} cf={}",
                    shortId(sessionId), registered.displayName(), registered.transport(),
                    registered.protocol(), registered.cloudflareProxied());
        } else {
            sessionRegistry.touch(sessionId);
        }

        return message;
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    private static String shortId(String id) {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }

    private record SessionPrincipal(String name) implements Principal {
        @Override
        public String getName() {
            return name;
        }
    }
}
