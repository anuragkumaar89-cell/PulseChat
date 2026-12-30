package com.anurag.pulsechat.config;

import com.anurag.pulsechat.service.ClientIpResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * Configures Spring's STOMP over WebSocket messaging engine:
 * - Native WebSocket endpoint at /ws for lowest-latency WSS/WS full-duplex traffic
 * - SockJS fallback endpoint at /ws-sockjs for restrictive proxy environments
 * - Pure in-memory simple pub/sub broker (/topic for broadcast, /queue for user-direct)
 * - Heartbeat scheduling and transport buffer limits tuned for concurrent sessions
 * - Handshake interceptor capturing Cloudflare / reverse-proxy headers
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    public static final String ATTR_REMOTE_ADDRESS = "pulsechat.remoteAddress";
    public static final String ATTR_PROTOCOL = "pulsechat.protocol";
    public static final String ATTR_CF_PROXIED = "pulsechat.cfProxied";
    public static final String ATTR_CF_RAY = "pulsechat.cfRay";
    public static final String ATTR_TRANSPORT_HINT = "pulsechat.transportHint";

    private final PulseChatProperties properties;
    private final StompLifecycleInterceptor stompLifecycleInterceptor;
    private final ClientIpResolver clientIpResolver;

    public WebSocketConfig(PulseChatProperties properties,
                           StompLifecycleInterceptor stompLifecycleInterceptor,
                           ClientIpResolver clientIpResolver) {
        this.properties = properties;
        this.stompLifecycleInterceptor = stompLifecycleInterceptor;
        this.clientIpResolver = clientIpResolver;
    }

    @Bean(name = "pulseChatBrokerScheduler")
    public ThreadPoolTaskScheduler heartbeatTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("pulsechat-hb-");
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        long hb = properties.getHeartbeatIntervalMs();
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{hb, hb})
                .setTaskScheduler(heartbeatTaskScheduler());
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = properties.getAllowedOriginPatterns().toArray(new String[0]);

        // Native WebSocket endpoint (lowest framing overhead, ideal behind Cloudflare WSS)
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(origins)
                .addInterceptors(edgeMetadataInterceptor("native"));

        // SockJS fallback endpoint for browsers/proxies that cannot upgrade to native WebSocket
        registry.addEndpoint("/ws-sockjs")
                .setAllowedOriginPatterns(origins)
                .addInterceptors(edgeMetadataInterceptor("sockjs"))
                .withSockJS()
                .setHeartbeatTime(properties.getHeartbeatIntervalMs())
                .setDisconnectDelay(5000);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompLifecycleInterceptor);
        registration.taskExecutor()
                .corePoolSize(Math.max(4, Runtime.getRuntime().availableProcessors()))
                .maxPoolSize(Math.max(8, Runtime.getRuntime().availableProcessors() * 2))
                .queueCapacity(1024);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(64 * 1024);      // 64 KB max inbound STOMP payload
        registration.setSendBufferSizeLimit(512 * 1024); // 512 KB per-session outbound buffer
        registration.setSendTimeLimit(15_000);           // 15 s send timeout prevents slow-loris leaks
    }

    private HandshakeInterceptor edgeMetadataInterceptor(String transportHint) {
        return new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request,
                                           ServerHttpResponse response,
                                           WebSocketHandler wsHandler,
                                           Map<String, Object> attributes) {
                ClientIpResolver.EdgeMetadata meta = clientIpResolver.resolve(request);
                attributes.put(ATTR_REMOTE_ADDRESS, meta.remoteAddress());
                attributes.put(ATTR_PROTOCOL, meta.protocol());
                attributes.put(ATTR_CF_PROXIED, meta.cloudflareProxied());
                if (meta.cfRay() != null) {
                    attributes.put(ATTR_CF_RAY, meta.cfRay());
                }
                attributes.put(ATTR_TRANSPORT_HINT, transportHint);
                return true;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request,
                                       ServerHttpResponse response,
                                       WebSocketHandler wsHandler,
                                       Exception exception) {
                // No-op
            }
        };
    }
}
