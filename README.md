# PulseChat — Real-Time Full-Duplex WebSocket Messaging Engine

> Low-latency, in-memory pub/sub messaging platform built with **Java 21**, **Spring Boot 3.5**, **WebSockets (STOMP/SockJS)**, **Maven**, and **Cloudflare Tunnel (WSS edge TLS)**.

![Java](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.6-6DB33F?logo=springboot)
![Protocol](https://img.shields.io/badge/Protocol-STOMP%20%2F%20SockJS-06b6d4)
![Storage](https://img.shields.io/badge/Storage-In--Memory%20(Zero%20DB%20I%2FO)-10b981)
![Edge](https://img.shields.io/badge/Edge-Cloudflare%20Tunnel%20WSS-F38020?logo=cloudflare)

---

## Architecture Overview

```mermaid
flowchart LR
    B1["Browser Session A<br/>(Native WS / SockJS)"]
    B2["Browser Session B<br/>(Native WS / SockJS)"]
    CF["Cloudflare Edge<br/>(SSL/TLS · WSS Upgrade)"]
    T["cloudflared Tunnel<br/>(No Open Inbound Ports)"]
    APP["PulseChat (Spring Boot)<br/>127.0.0.1:8080"]
    BRK["Simple In-Memory<br/>STOMP Pub/Sub Broker"]
    SR["SessionRegistry<br/>(ConcurrentHashMap)"]
    RR["RoomRegistry<br/>(Bounded Ring Buffer)"]
    MS["MetricsService<br/>(ns Dispatch Histograms)"]

    B1 <-->|"WSS / HTTPS"| CF
    B2 <-->|"WSS / HTTPS"| CF
    CF <-->|"Encrypted Tunnel"| T
    T <-->|"http://127.0.0.1:8080"| APP
    APP <--> BRK
    APP --> SR
    APP --> RR
    APP --> MS
```

---

## Key Engineering Highlights

- **Full-Duplex STOMP over WebSocket (`/ws`) & SockJS Fallback (`/ws-sockjs`)**: Simultaneous low-latency messaging across concurrent browser sessions with configurable heartbeat scheduling (`10s / 10s`), send buffer limits, and message size caps.
- **Zero Database I/O Hot Path**: Messages, active session metadata, and topic subscriptions live purely in memory using `ConcurrentHashMap`, `ConcurrentLinkedDeque`, `LongAdder`, and atomic primitives — eliminating persistent DB I/O overhead.
- **Bounded Ring-Buffer History**: Each room retains the latest `N` messages (default `200`) in memory with automatic FIFO eviction, giving newly joined tabs immediate context with strict `O(rooms × capacity)` memory bounds.
- **Ephemeral Session Lifecycle Management**: Spring event listeners (`SessionSubscribeEvent`, `SessionUnsubscribeEvent`, `SessionDisconnectEvent`) plus a `ChannelInterceptor` handle session registration, ephemeral Principal binding (for `/user/queue/pong` direct replies without login), presence broadcasting, and atomic leak-free cleanup on disconnect.
- **Sub-Millisecond Dispatch Observability**: Every broadcast and `/app/ping` echo is timed with `System.nanoTime()` and aggregated into lock-free `min / avg / p50 / p95 / p99 / max` microsecond percentiles pushed live over `/topic/metrics`.
- **Cloudflare Edge & Secure Tunnel Ready**: Includes `ClientIpResolver` (extracting `CF-Connecting-IP`, `CF-Ray`, `CF-Visitor`, `X-Forwarded-Proto`), `server.forward-headers-strategy=framework`, `Dockerfile`, `docker-compose.yml` (with optional `cloudflared` profile), systemd unit bound to `127.0.0.1`, and `deploy/cloudflare/setup-tunnel.sh`.
- **Polished Real-Time Frontend**: Self-contained responsive 3-column UI (dark/light theme) featuring multi-room channels, dynamic ephemeral room creation, live typing indicators, emoji reactions, reply-to threading, `@mention` highlighting, message search, presence roster, live SVG latency sparkline, **interactive 20× STOMP ping benchmark**, and a rolling STOMP frame wire inspector.
- **Automated Maven Build & CI**: Clean `pom.xml`, unit + full random-port WebSocket integration tests, and GitHub Actions CI (`.github/workflows/ci.yml`).

---

## Project Structure

```
PulseChat/
├── pom.xml
├── Dockerfile
├── docker-compose.yml
├── .github/workflows/ci.yml
├── PROJECT_REPORT.md                 # Comprehensive architecture & interview guide
├── deploy/cloudflare/
│   ├── config.yml.template           # cloudflared ingress configuration
│   ├── setup-tunnel.sh               # Ubuntu / AWS EC2 tunnel setup script
│   ├── nginx-reference.conf          # Reference WSS upgrade proxy config
│   └── systemd/pulsechat.service     # Hardened systemd daemon (127.0.0.1 bind)
└── src/
    ├── main/java/com/anurag/pulsechat/
    │   ├── config/                   # WebSocketConfig, StompLifecycleInterceptor, properties
    │   ├── controller/               # ChatController (STOMP), RoomApiController, MetricsApiController
    │   ├── exception/                # GlobalExceptionHandler
    │   ├── listener/                 # WebSocketEventListener (subscribe/unsubscribe/disconnect)
    │   ├── model/                    # Domain records & DTOs
    │   └── service/                  # SessionRegistry, RoomRegistry, MetricsService, ClientIpResolver
    ├── main/resources/
    │   ├── application.yml
    │   └── static/                   # Responsive HTML/CSS/ES-Module UI + vendored STOMP/SockJS
    └── test/java/com/anurag/pulsechat/
        ├── SessionRegistryTest.java
        ├── RoomRegistryTest.java
        ├── MetricsServiceTest.java
        ├── ClientIpResolverTest.java
        └── PulseChatWebSocketIntegrationTest.java
```

---

## Quick Start (Local)

### Prerequisites
- **JDK 21+**
- **Maven 3.9+** (or use the project with your installed `mvn`)

### Run Tests & Build JAR
```bash
mvn test
mvn clean package
```

### Start the Server
```bash
java -jar target/pulsechat.jar
```
Open **http://localhost:8080** in **two browser tabs**, choose two display names, and watch real-time broadcast messaging, presence updates, reactions, typing indicators, and sub-millisecond dispatch telemetry in action!

---

## Messaging & REST API Contract

### STOMP Endpoints
| Direction | Destination | Description |
| :--- | :--- | :--- |
| Connect | `/ws` | Native WebSocket STOMP endpoint (recommended for `wss://`) |
| Connect | `/ws-sockjs` | SockJS fallback STOMP endpoint |
| Publish | `/app/rooms/{roomId}/send` | Broadcast a chat message (supports optional `replyToId`) |
| Publish | `/app/rooms/{roomId}/typing` | Send ephemeral typing indicator |
| Publish | `/app/rooms/{roomId}/react` | Toggle an emoji reaction on a buffered message |
| Publish | `/app/session/rename` | Update display name and sync room presence |
| Publish | `/app/ping` | Direct latency probe (replies on `/user/queue/pong`) |
| Subscribe | `/topic/rooms/{roomId}` | Room broadcast stream (`CHAT`, `JOIN`, `LEAVE`, `REACTION`, `RENAME`, `SYSTEM`) |
| Subscribe | `/topic/rooms/{roomId}/presence` | Live room member roster & count |
| Subscribe | `/topic/rooms/{roomId}/typing` | Ephemeral typing events |
| Subscribe | `/topic/rooms` | Live channel directory updates |
| Subscribe | `/topic/metrics` | Engine telemetry snapshot (every 2s while active) |
| Subscribe | `/user/queue/pong` | Session-scoped latency probe response |

### REST Endpoints
| Method | Path | Description |
| :--- | :--- | :--- |
| `GET` | `/api/health` | Health check (`status`, `storage`, `activeSessions`, `activeRooms`) |
| `GET` | `/api/metrics` | Current telemetry & microsecond latency percentiles |
| `GET` | `/api/sessions` | Active ephemeral sessions snapshot |
| `GET` | `/api/rooms` | Channel directory with live subscriber counts |
| `POST` | `/api/rooms` | Create a new custom ephemeral pub/sub room |
| `GET` | `/api/rooms/{roomId}/history` | Recent bounded in-memory message history |
| `GET` | `/api/rooms/{roomId}/presence` | Current subscribers for a room |

---

## Deploy with Docker & Cloudflare Tunnel (Zero Open Ports)

```bash
# Option 1: Local container (bound strictly to 127.0.0.1:8080)
docker compose up --build -d

# Option 2: With Cloudflare Tunnel sidecar (set CLOUDFLARE_TUNNEL_TOKEN in .env)
cp .env.example .env
docker compose --profile cloudflare up --build -d
```

For bare-metal Ubuntu / AWS EC2 deployment with `systemd` and `cloudflared`, see [`deploy/cloudflare/setup-tunnel.sh`](deploy/cloudflare/setup-tunnel.sh) and [`deploy/cloudflare/systemd/pulsechat.service`](deploy/cloudflare/systemd/pulsechat.service).

---

## Documentation
- Read the comprehensive architecture breakdown, design decisions, tradeoffs, and interview Q&A guide in [`PROJECT_REPORT.md`](PROJECT_REPORT.md).

## Author
**Anurag Kumar** — B.Tech CSIT, ITER (SOA University) · [GitHub](https://github.com/anuragkumaar89-cell)
