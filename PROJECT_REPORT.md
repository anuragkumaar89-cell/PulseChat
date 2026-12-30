# PulseChat — Comprehensive Project Report & Interview Prep Guide

**Project Title:** PulseChat – Real-Time Full-Duplex WebSocket Messaging Engine  
**Author:** Anurag Kumar  
**Tech Stack:** Java 21, Spring Boot 3.5.6, WebSockets (STOMP / SockJS), Maven, Docker, Cloudflare Tunnel (SSL/TLS & WSS Edge Routing), Git / GitHub Actions  

---

## 1. Executive Summary

PulseChat is a **low-latency, full-duplex, in-memory broadcast messaging platform** engineered with Spring Boot and STOMP over WebSockets (with SockJS fallback). Unlike traditional CRUD chat applications that persist every message to a relational or NoSQL database on the write path, PulseChat is architected specifically for **ephemeral, real-time pub/sub communication** — eliminating database I/O overhead to achieve **sub-millisecond server-side broker dispatch latency**.

Every requirement from the resume description maps directly to implemented, tested code and deployment assets in this repository:

| Resume Bullet Point | Concrete Implementation |
| :--- | :--- |
| *In-memory broadcast messaging platform using Spring Boot and WebSocket protocols (STOMP/SockJS)* | `WebSocketConfig`, `ChatController`, native `/ws` + SockJS `/ws-sockjs` endpoints, simple in-memory broker (`/topic`, `/queue`), heartbeats, transport limits, and a self-hosted STOMP/SockJS frontend. |
| *Ephemeral session lifecycle management & pub/sub topic routing, eliminating DB I/O for sub-ms latency* | `SessionRegistry` (`ConcurrentHashMap`), `RoomRegistry` (bounded `ConcurrentLinkedDeque` ring buffer), `StompLifecycleInterceptor`, `WebSocketEventListener`, `MetricsService` (`System.nanoTime()` sliding-window p50/p95/p99 percentiles in µs). |
| *Cloud infrastructure routed through Cloudflare with edge SSL/TLS (WSS upgrade) & secure tunnel without exposing private ports* | `ClientIpResolver` (`CF-Connecting-IP`, `CF-Ray`, `CF-Visitor`, `X-Forwarded-Proto`), `forward-headers-strategy: framework`, `deploy/cloudflare/` (`config.yml.template`, `setup-tunnel.sh`, `pulsechat.service`, `nginx-reference.conf`), `Dockerfile`, `docker-compose.yml`. |
| *Git version control, automated build packaging & dependency management with Maven* | `pom.xml`, `.mvn/wrapper/`, `.gitignore`, GitHub Actions CI (`.github/workflows/ci.yml`), JUnit 5 unit & random-port WebSocket integration tests, clean Git history. |

---

## 2. Why WebSockets + STOMP + SockJS? (Core Protocol Concepts)

### 2.1 Why Not HTTP Polling or Long Polling?
- **Short polling** wastes bandwidth sending repeated HTTP headers every second with empty responses.
- **Long polling** reduces wasted requests but still tears down/re-establishes HTTP requests after every single message.
- **Server-Sent Events (SSE)** are unidirectional (server → client only).
- **WebSocket (RFC 6455)** starts with an **HTTP/1.1 `Upgrade: websocket`** handshake (`101 Switching Protocols`) and upgrades the underlying TCP socket into a **persistent, full-duplex, bi-directional framed channel** with minimal framing overhead (2–14 bytes per frame instead of hundreds of bytes of HTTP headers).

### 2.2 Why STOMP on Top of WebSockets?
Raw WebSockets only move unstructured text/binary frames — they don't define routing, rooms, subscriptions, headers, or acknowledgments. **STOMP (Simple Text Oriented Messaging Protocol)** adds lightweight pub/sub semantics directly on top of WebSockets:
- `CONNECT` / `CONNECTED` — establishes logical session & heartbeats (`10000ms,10000ms`).
- `SUBSCRIBE` / `UNSUBSCRIBE` — maps clients to topic destinations (`/topic/rooms/general`).
- `SEND` — publishes a message to an application handler (`/app/rooms/general/send`).
- `MESSAGE` — broker fans out the message to all subscribers of that topic.
- `DISCONNECT` — graceful teardown.

### 2.3 Why Provide Both Native WebSocket (`/ws`) and SockJS (`/ws-sockjs`)?
- **Native WebSocket (`/ws`)** is the primary choice: lowest framing overhead, zero emulation layers, clean `wss://` upgrade through Cloudflare.
- **SockJS (`/ws-sockjs`)** is an automatic fallback layer that gracefully degrades to HTTP streaming or XHR long-polling if a corporate firewall, legacy proxy, or browser blocks the WebSocket `Upgrade` handshake.

---

## 3. System Architecture & Component Deep Dive

### 3.1 Message Flow (End-to-End Request Lifecycle)

```
Client A (Browser)                                   Spring Boot Server                         Client B (Browser)
  │                                                         │                                         │
  │── HTTP GET /ws (Upgrade: websocket) ───────────────────>│                                         │
  │   (Behind Cloudflare: WSS terminated at edge,           │─ HandshakeInterceptor (ClientIpResolver)│
  │    forwarded over tunnel with CF-Connecting-IP,         │  extracts IP, protocol (WSS/WS), CF-Ray │
  │    CF-Ray, X-Forwarded-Proto: https)                    │                                         │
  │<── 101 Switching Protocols ─────────────────────────────│                                         │
  │                                                         │                                         │
  │── STOMP CONNECT (X-Display-Name, X-Avatar-Color) ──────>│─ StompLifecycleInterceptor.preSend()    │
  │                                                         │  1. Assigns ephemeral SessionPrincipal  │
  │                                                         │  2. Registers session in SessionRegistry│
  │<── STOMP CONNECTED (user-name: <sessionId>) ────────────│                                         │
  │                                                         │                                         │
  │── STOMP SUBSCRIBE /topic/rooms/general ────────────────>│─ WebSocketEventListener.onSubscribe()   │
  │                                                         │  1. Adds sessionId to room subscriber   │
  │                                                         │  2. Broadcasts JOIN + updated presence  │
  │                                                         │                                         │
  │── STOMP SEND /app/rooms/general/send ──────────────────>│─ ChatController.sendMessage()           │
  │                                                         │  1. startNs = System.nanoTime()         │
  │                                                         │  2. Resolves sender from server registry│
  │                                                         │  3. Appends to bounded ring buffer      │
  │                                                         │  4. convertAndSend("/topic/rooms/...")  │
  │                                                         │  5. Records elapsed ns in MetricsService│
  │<── STOMP MESSAGE (with serverDispatchMicros) ───────────│────────────────────────────────────────>│
```

### 3.2 Key Backend Classes & Responsibilities

1. **`WebSocketConfig.java`**
   - Enables Spring's STOMP broker via `@EnableWebSocketMessageBroker`.
   - Registers `/ws` (native) and `/ws-sockjs` (SockJS fallback) with configurable allowed origin patterns.
   - Enables the in-memory simple broker for `/topic` (one-to-many broadcast) and `/queue` (one-to-one user-direct replies).
   - Configures a dedicated `ThreadPoolTaskScheduler` (`pulsechat-hb-`) for **10s bi-directional STOMP heartbeats**, detecting dead/silent TCP connections promptly.
   - Tunes `WebSocketTransportRegistration`:
     - `messageSizeLimit = 64 KB` (protects against oversized payload abuse)
     - `sendBufferSizeLimit = 512 KB` (caps memory per slow consumer)
     - `sendTimeLimit = 15 s` (evicts stalled connections)
   - Tunes `configureClientInboundChannel` executor core/max pool sizes based on `Runtime.getRuntime().availableProcessors()`.

2. **`StompLifecycleInterceptor.java`**
   - Implements `ChannelInterceptor` on the inbound client channel.
   - On `CONNECT`: binds an ephemeral `SessionPrincipal(sessionId)` so `@SendToUser("/queue/pong")` works per browser tab **without requiring login or Spring Security**.
   - Reads handshake attributes (IP, protocol, Cloudflare proxy flag, `CF-Ray`) and native headers (`X-Display-Name`, `X-Avatar-Color`, `X-Client-Transport`) and registers the session in `SessionRegistry`.

3. **`SessionRegistry.java`**
   - Pure in-memory session lifecycle store backed by:
     - `ConcurrentHashMap<String, MutableSession> sessions` — `O(1)` lookup, register, and removal.
     - `ConcurrentHashMap<String, Set<String>> roomSubscribers` — `O(1)` per-room subscriber tracking using `ConcurrentHashMap.newKeySet()`.
   - Sanitizes display names (strips control chars / `<` `>`, enforces length 24) and validates avatar colors against an allowlist.
   - **Atomic disconnect cleanup**: `remove(sessionId)` deletes the session record AND removes it from every room set (deleting empty sets to avoid retaining unused keys).
   - **Anti-spoofing**: `ChatController` always looks up the authoritative sender name from `SessionRegistry` by server-assigned `sessionId`, never blindly trusting the client payload's `sender` field.

4. **`RoomRegistry.java`**
   - Manages default rooms (`general`, `engineering`, `devops`, `random`) plus dynamically created ephemeral custom rooms (capped by `maxCustomRooms`, default `50`).
   - Uses a **bounded ring buffer** per room (`ConcurrentLinkedDeque<ChatMessage>` + `ConcurrentHashMap<String, ChatMessage>` index for `O(1)` reply-to lookups and reaction toggles).
   - Automatically evicts the oldest message when `bufferSize > roomHistoryCapacity` (default `200`), guaranteeing strict **`O(rooms × capacity)` memory usage** so the JVM cannot run out of memory even under heavy traffic.
   - Scheduled sweep (`@Scheduled(fixedDelay = 60_000L)`) reclaims empty custom rooms after their idle TTL (`30 min`).

5. **`WebSocketEventListener.java`**
   - Handles Spring's `SessionSubscribeEvent`, `SessionUnsubscribeEvent`, and `SessionDisconnectEvent`.
   - Tracks `subscriptionId -> roomId` per session so explicit `UNSUBSCRIBE` frames accurately remove room membership when users switch channels.
   - Broadcasts `JOIN` / `LEAVE` system messages and updated `PresenceEvent` rosters to `/topic/rooms/{roomId}/presence`.

6. **`MetricsService.java`**
   - Lock-free telemetry collector avoiding synchronized bottlenecks on the hot path:
     - `LongAdder` for total connections, disconnects, messages routed, typing events, reactions, and pings (far lower contention than `AtomicLong` under multi-core load).
     - `AtomicLong` for peak concurrent sessions and rate checkpoints.
     - Fixed-size circular buffer (`latencySamplesNanos`, default 2,048 samples) storing nanosecond broker dispatch timings.
     - Computes exact **min, avg, p50, p95, p99, max** latency in microseconds (`µs`).
   - Scheduled broadcaster pushes `MetricsSnapshot` to `/topic/metrics` every 2 seconds **only when at least one session is connected** (zero idle CPU churn).

7. **`ClientIpResolver.java`**
   - Respects Cloudflare & reverse-proxy forwarding headers in priority order:
     1. `CF-Connecting-IP` (true visitor IP added by Cloudflare Edge)
     2. First IP in `X-Forwarded-For`
     3. Raw TCP socket remote address
   - Detects TLS/WSS upgrade via `X-Forwarded-Proto: https` or `CF-Visitor: {"scheme":"https"}` and captures `CF-Ray` trace ID so the UI can show whether traffic arrived directly (`WS`) or through Cloudflare Edge (`WSS·CF`).

8. **`ChatController.java`**
   - `/app/rooms/{roomId}/send`: validates length & room existence, resolves reply quote, appends to ring buffer, stamps `serverDispatchMicros`, broadcasts to `/topic/rooms/{roomId}`, records total dispatch latency including `convertAndSend`.
   - `/app/rooms/{roomId}/typing`: broadcasts ephemeral typing state (never stored in ring buffer).
   - `/app/rooms/{roomId}/react`: atomically toggles emoji reaction sets on buffered messages.
   - `/app/session/rename`: updates authoritative display name and notifies subscribed rooms.
   - `/app/ping` → `@SendToUser("/queue/pong")`: echoes sequence number + nanosecond server dispatch time for live benchmarking.

---

## 4. Sub-Millisecond Dispatch Latency Explained

Why is PulseChat able to achieve sub-millisecond **server-side dispatch latency**?

1. **Zero Database / Disk I/O**: A typical SQL `INSERT` + commit takes 1–15 ms (and much more over a network or under lock contention). PulseChat writes only to in-memory concurrent structures (`~1–5 µs`).
2. **Zero Blocking Locks on the Hot Path**: Uses `ConcurrentHashMap`, `ConcurrentLinkedDeque`, `LongAdder`, and lock-free ring buffers instead of `synchronized` methods or global locks.
3. **In-Memory Broker Fan-Out**: Spring's `SimpleBrokerMessageHandler` pushes serialized STOMP frames directly onto outbound WebSocket channels without hopping through an external broker over TCP.
4. **Honest Measurement Distinction** (great interview point!):
   - **Server-side dispatch latency (`µs` / `< 1 ms`)**: time from handler entry (`System.nanoTime()`) through validation, ring-buffer append, and broker dispatch (`convertAndSend`). Measured inside the JVM.
   - **End-to-end RTT (`ms`)**: includes network travel (user browser ↔ Cloudflare Edge ↔ tunnel ↔ server ↔ back). Measured directly in the browser using the built-in **"Run Probe"** button (20 STOMP pings over `/app/ping` → `/user/queue/pong`).

Being crystal clear about the difference between **server dispatch time** and **network RTT** immediately signals senior-level engineering maturity in interviews!

---

## 5. Cloudflare Tunnel & Edge Security Architecture

Traditional deployment exposes port `80`/`443` (or `8080`) on a cloud VM's firewall / AWS Security Group, increasing attack surface (port scanning, direct-to-origin DDoS, SSL certificate renewal chores).

PulseChat uses **Cloudflare Tunnel (`cloudflared`)** instead:
1. The Spring Boot JAR runs under a hardened systemd service bound strictly to **`127.0.0.1:8080`** (loopback only — unreachable from the internet).
2. `cloudflared` runs inside the server/container and initiates an **outbound-only** encrypted QUIC/HTTP2 tunnel to Cloudflare's global edge network.
3. Public users connect via `https://pulsechat.yourdomain.com` and upgrade to **`wss://pulsechat.yourdomain.com/ws`**.
4. Cloudflare terminates **edge SSL/TLS** (automatic certs + DDoS protection + HTTP/2/3), transparently upgrades WebSocket connections, and forwards frames through the private tunnel to `http://127.0.0.1:8080` with `CF-Connecting-IP`, `CF-Ray`, and `X-Forwarded-Proto: https`.
5. Spring Boot honors those headers (`server.forward-headers-strategy: framework`), and the frontend dynamically chooses `wss://` when `window.location.protocol === "https:"` and `ws://` when local.
6. **Zero inbound ports** need to be opened on AWS Security Groups or `ufw` (except SSH for admin, or even SSH can be routed through Cloudflare Access).

---

## 6. Concurrency, Reliability & Security Decisions

| Concern | How PulseChat Handles It |
| :--- | :--- |
| **Thread Safety** | `ConcurrentHashMap`, `ConcurrentHashMap.newKeySet()`, `ConcurrentLinkedDeque`, `LongAdder`, `AtomicLong`, `AtomicInteger`, immutable Java `record` DTOs. |
| **Memory Leak Prevention** | Bounded room ring buffers (`200` msgs), atomic teardown on `SessionDisconnectEvent`, empty subscriber set removal, scheduled idle custom room eviction, max custom rooms cap (`50`), send buffer & timeout caps. |
| **Sender Spoofing** | Server always resolves sender name & avatar color from `SessionRegistry` by `sessionId`, ignoring client-supplied sender names on `/send`. |
| **XSS Protection** | Display names stripped of `<`, `>`, and control characters server-side **and** all rendered message text/metadata strictly HTML-escaped in `ui.js` before inline formatting. |
| **DoS / Abuse Guards** | `64 KB` max inbound STOMP frame size, `2,000` char message cap, `512 KB` outbound buffer limit, `15 s` send timeout, non-root Docker user, systemd hardening flags (`NoNewPrivileges`, `ProtectSystem=strict`). |
| **Graceful Shutdown** | `server.shutdown: graceful` with `10s` drain timeout. |

---

## 7. Tradeoffs & Future Scaling Roadmap

An interviewer will almost certainly ask: *"What happens if you run 3 instances of PulseChat behind a load balancer?"*

### Current Limitation (Single-Node Simple Broker)
- Spring's built-in simple broker keeps subscriptions, room buffers, and session registries in a **single JVM's RAM**.
- If two users connect to two different server instances behind a round-robin load balancer, messages sent on Node A won't reach Node B.

### How to Scale Horizontally (Your Answer!)
1. **Replace the simple broker with an external STOMP relay** (`enableStompBrokerRelay`) backed by **RabbitMQ (STOMP plugin)** or **ActiveMQ**, **OR** add **Redis Pub/Sub** as a lightweight backplane so every node publishes/subscribes to shared channel topics.
2. **Externalize ephemeral state** (`SessionRegistry`, short-term ring buffer via Redis Streams / Lists with `LTRIM`) while still avoiding heavyweight relational DB writes.
3. **Add rate limiting** (e.g., per-session token bucket in `ChannelInterceptor`) to prevent chat flooding.
4. **Integrate CloudAuth** (your second resume project!) via JWT validation on STOMP `CONNECT` frames for authenticated RBAC channels and optional async message persistence (write-behind queue to MySQL) for audit channels.
5. **Observability upgrade**: export Micrometer metrics to Prometheus + Grafana dashboards for multi-node p99 latency tracking.

---

## 8. Build, Testing & CI Strategy

- **Build Tool**: Maven (`pom.xml`) with Spring Boot `3.5.6` parent, targeting Java `21`.
- **Unit Tests**:
  - `SessionRegistryTest`: lifecycle, sanitization, sorting, and **8-thread concurrency churn stress test** confirming zero dangling state.
  - `RoomRegistryTest`: default rooms, FIFO bounded ring-buffer eviction, room slug/duplicate/limit validation, atomic reaction toggling.
  - `MetricsServiceTest`: empty safety, exact microsecond percentile math (`min/avg/p50/p95/p99/max`), snapshot metadata.
  - `ClientIpResolverTest`: Cloudflare header extraction (`CF-Connecting-IP`, `CF-Ray`, `CF-Visitor`) vs local fallback.
- **Integration Test**:
  - `PulseChatWebSocketIntegrationTest`: boots the real Spring Boot context on a random port, connects **two real STOMP WebSocket clients**, verifies pub/sub broadcast delivery, room topic isolation, direct `/app/ping` → `/user/queue/pong` echo, `/api/health`, and clean disconnect teardown.
- **CI Pipeline (`.github/workflows/ci.yml`)**: Runs `mvn -B test` and `mvn -B package -DskipTests` on every push and PR, uploading `pulsechat.jar` as a build artifact.

---

## 9. Top Interview Questions & Crisp Answers

**Q1. Walk me through PulseChat in 60 seconds.**  
> "PulseChat is a real-time, full-duplex WebSocket messaging engine built with Java 21, Spring Boot, STOMP, and SockJS. It routes multi-room pub/sub broadcasts purely in memory using `ConcurrentHashMap` registries and bounded ring buffers, eliminating database I/O to keep server dispatch latency sub-millisecond. I added real-time telemetry (p50/p95/p99 dispatch latency in microseconds), an interactive ping benchmark, and production deployment through Cloudflare Tunnel so all traffic upgrades to WSS at the edge without exposing any private server ports."

**Q2. What happens under the hood when a user sends a message?**  
> "The browser publishes a STOMP `SEND` frame to `/app/rooms/{roomId}/send` over the persistent WebSocket connection. Spring routes it to `ChatController.sendMessage()`, which starts a `System.nanoTime()` timer, looks up the sender's verified identity from `SessionRegistry`, appends the message to the room's bounded `ConcurrentLinkedDeque` ring buffer (evicting oldest entries past 200), stamps dispatch duration, and calls `SimpMessagingTemplate.convertAndSend()` to fan it out via the in-memory broker to every client subscribed to `/topic/rooms/{roomId}`. Finally, it records total elapsed nanoseconds in `MetricsService`."

**Q3. How do you prevent memory leaks if a user closes their browser tab or loses Wi-Fi?**  
> "Three layers protect memory: (1) STOMP `10s/10s` heartbeats detect silent dead sockets, (2) `WebSocketEventListener` listens to `SessionDisconnectEvent` and atomically removes the session from `SessionRegistry` and every room subscriber set (deleting empty sets), and (3) every room's message history is capped by a fixed ring buffer while idle custom rooms expire via a scheduled sweep."

**Q4. Why did you use `LongAdder` instead of `AtomicLong` for message counters?**  
> "Under high concurrency across multiple Tomcat/broker threads, a single `AtomicLong` suffers CAS contention on one cache line. `LongAdder` stripes counters across cells per thread and sums them only when a snapshot is read every 2 seconds, dramatically reducing contention on the hot path."

**Q5. How does Cloudflare Tunnel improve security compared to opening port 8080 on AWS EC2?**  
> "The app binds only to `127.0.0.1:8080` and the EC2 Security Group keeps inbound HTTP/8080 closed. `cloudflared` opens an outbound-only encrypted tunnel to Cloudflare's edge. Visitors get edge SSL/TLS (`wss://`), DDoS protection, and proxy headers (`CF-Connecting-IP`, `CF-Ray`), while my origin server IP and private ports are never directly exposed."

**Q6. Why use `System.nanoTime()` instead of `System.currentTimeMillis()` for latency?**  
> "`currentTimeMillis()` is wall-clock time (subject to NTP jumps and millisecond granularity — too coarse to measure sub-millisecond dispatch). `System.nanoTime()` is monotonic and has nanosecond precision, which is the only correct API for measuring elapsed durations."

**Q7. How does `@SendToUser("/queue/pong")` work without user login or Spring Security?**  
> "During the STOMP `CONNECT` frame, `StompLifecycleInterceptor` attaches a lightweight ephemeral `SessionPrincipal` whose name is the session ID. That lets Spring's user-destination resolver route `/user/queue/pong` back to the exact browser tab that sent `/app/ping` with zero database or login overhead."

**Q8. How would you connect PulseChat with your second project, CloudAuth?**  
> "CloudAuth handles registration, login, and RBAC backed by MySQL. I'd issue a signed JWT from CloudAuth, pass it in the STOMP `CONNECT` `Authorization` header, validate it in `StompLifecycleInterceptor`, and enforce role-based access to private or admin rooms — keeping authentication centralized while PulseChat remains stateless and ultra-fast on the messaging path."
