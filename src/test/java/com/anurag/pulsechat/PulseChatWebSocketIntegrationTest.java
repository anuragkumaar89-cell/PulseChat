package com.anurag.pulsechat;

import com.anurag.pulsechat.model.ChatMessage;
import com.anurag.pulsechat.model.MessageType;
import com.anurag.pulsechat.model.PingRequest;
import com.anurag.pulsechat.model.PongResponse;
import com.anurag.pulsechat.service.SessionRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PulseChatWebSocketIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private SessionRegistry sessionRegistry;

    @Test
    void healthEndpointReportsInMemoryEngineUp() {
        @SuppressWarnings("unchecked")
        Map<String, Object> body = restTemplate.getForObject("http://127.0.0.1:" + port + "/api/health", Map.class);
        assertThat(body).isNotNull();
        assertThat(body.get("status")).isEqualTo("UP");
        assertThat(body.get("storage")).isEqualTo("IN_MEMORY");
    }

    @Test
    void fullDuplexBroadcastAndPingPongAndDisconnectCleanup() throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());

        String url = "ws://127.0.0.1:" + port + "/ws";

        StompHeaders headersA = new StompHeaders();
        headersA.add("X-Display-Name", "Alice");
        headersA.add("X-Avatar-Color", "#6366f1");

        StompHeaders headersB = new StompHeaders();
        headersB.add("X-Display-Name", "Bob");
        headersB.add("X-Avatar-Color", "#06b6d4");

        StompSession sessionA = client.connectAsync(url, new WebSocketHttpHeaders(), headersA, new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);
        StompSession sessionB = client.connectAsync(url, new WebSocketHttpHeaders(), headersB, new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);

        BlockingQueue<ChatMessage> engineeringQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ChatMessage> generalQueue = new LinkedBlockingQueue<>();
        BlockingQueue<PongResponse> pongQueue = new LinkedBlockingQueue<>();

        sessionB.subscribe("/topic/rooms/engineering", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return ChatMessage.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                engineeringQueue.offer((ChatMessage) payload);
            }
        });

        sessionA.subscribe("/topic/rooms/general", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return ChatMessage.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                generalQueue.offer((ChatMessage) payload);
            }
        });

        sessionA.subscribe("/user/queue/pong", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return PongResponse.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                pongQueue.offer((PongResponse) payload);
            }
        });

        // Allow SUBSCRIBE events to register on broker
        Thread.sleep(200);

        ChatMessage outbound = new ChatMessage();
        outbound.setContent("Hello PulseChat in-memory broker!");
        sessionA.send("/app/rooms/engineering/send", outbound);

        // Verify Bob receives the CHAT message on #engineering with dispatch latency populated
        ChatMessage received = pollForChat(engineeringQueue, 5);
        assertThat(received).isNotNull();
        assertThat(received.getContent()).isEqualTo("Hello PulseChat in-memory broker!");
        assertThat(received.getSender()).isEqualTo("Alice");
        assertThat(received.getServerDispatchMicros()).isNotNull().isGreaterThanOrEqualTo(0.0);

        // Verify room topic isolation: #general does NOT receive #engineering chat message
        ChatMessage leaked = pollForChat(generalQueue, 1);
        assertThat(leaked).isNull();

        // Verify direct session-scoped /app/ping -> /user/queue/pong echo
        sessionA.send("/app/ping", new PingRequest(7L, System.currentTimeMillis()));
        PongResponse pong = pongQueue.poll(5, TimeUnit.SECONDS);
        assertThat(pong).isNotNull();
        assertThat(pong.seq()).isEqualTo(7L);
        assertThat(pong.serverDispatchMicros()).isGreaterThanOrEqualTo(0.0);

        // Disconnect both sessions and confirm zero dangling entries in SessionRegistry
        sessionA.disconnect();
        sessionB.disconnect();
        client.stop();

        long deadline = System.currentTimeMillis() + 3000;
        while (sessionRegistry.getActiveSessionCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(sessionRegistry.getActiveSessionCount()).isZero();
    }

    private ChatMessage pollForChat(BlockingQueue<ChatMessage> queue, long timeoutSeconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + (timeoutSeconds * 1000);
        while (System.currentTimeMillis() < deadline) {
            long remaining = Math.max(50, deadline - System.currentTimeMillis());
            ChatMessage msg = queue.poll(remaining, TimeUnit.MILLISECONDS);
            if (msg == null) {
                return null;
            }
            if (msg.getType() == MessageType.CHAT) {
                return msg;
            }
        }
        return null;
    }
}
