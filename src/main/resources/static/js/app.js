/**
 * PulseChat Client Engine
 * Drives full-duplex STOMP messaging over Native WebSocket (/ws) or SockJS (/ws-sockjs),
 * automatically upgrading to WSS when served behind HTTPS / Cloudflare Tunnel.
 */

import {
    AVATAR_PALETTE,
    EMOJI_PICKER_LIST,
    RANDOM_HANDLES,
    appendFrameLog,
    formatLatencyBadge,
    initials,
    renderMessages,
    renderPresenceList,
    renderRoomList,
    shortSessionId,
    showToast
} from "./ui.js";
import { updateTelemetryUI } from "./metrics.js";

const state = {
    displayName: sessionStorage.getItem("pulsechat.name") || "",
    avatarColor: sessionStorage.getItem("pulsechat.color") || AVATAR_PALETTE[0],
    transport: sessionStorage.getItem("pulsechat.transport") || "native",
    currentRoomId: sessionStorage.getItem("pulsechat.room") || "general",
    rooms: [],
    messagesByRoom: new Map(),
    unreadCounts: new Map(),
    presenceByRoom: new Map(),
    typingUsers: new Map(), // roomId -> Map(sender -> timeoutId)
    replyTarget: null,
    searchQuery: "",
    connected: false,
    manualDisconnect: false,
    mySessionId: null,
    stompClient: null,
    activeSubs: new Map(), // key -> STOMP subscription
    typingTimer: null,
    isTypingSent: false,
    // Interactive latency probe state
    probeActive: false,
    probeResults: [],
    probePending: new Map(),
    probeTotal: 20
};

// DOM references
const el = {
    appShell: document.getElementById("appShell"),
    leftSidebar: document.getElementById("leftSidebar"),
    rightInspector: document.getElementById("rightInspector"),
    mobileBackdrop: document.getElementById("mobileBackdrop"),
    connectionBanner: document.getElementById("connectionBanner"),
    connectionLabel: document.getElementById("connectionLabel"),
    protocolChip: document.getElementById("protocolChip"),
    roomList: document.getElementById("roomList"),
    currentRoomName: document.getElementById("currentRoomName"),
    currentRoomDesc: document.getElementById("currentRoomDesc"),
    currentRoomSubscribers: document.getElementById("currentRoomSubscribers"),
    messageViewport: document.getElementById("messageViewport"),
    messageList: document.getElementById("messageList"),
    jumpBottomBtn: document.getElementById("jumpBottomBtn"),
    typingDots: document.getElementById("typingDots"),
    typingText: document.getElementById("typingText"),
    messageSearchInput: document.getElementById("messageSearchInput"),
    composerForm: document.getElementById("composerForm"),
    messageInput: document.getElementById("messageInput"),
    sendBtn: document.getElementById("sendBtn"),
    charCounter: document.getElementById("charCounter"),
    lastDispatchMeta: document.getElementById("lastDispatchMeta"),
    replyBanner: document.getElementById("replyBanner"),
    replyBannerSender: document.getElementById("replyBannerSender"),
    replyBannerPreview: document.getElementById("replyBannerPreview"),
    emojiBtn: document.getElementById("emojiBtn"),
    emojiPopover: document.getElementById("emojiPopover"),
    profileAvatar: document.getElementById("profileAvatar"),
    profileName: document.getElementById("profileName"),
    profileTransport: document.getElementById("profileTransport"),
    presenceList: document.getElementById("presenceList"),
    presenceRoomLabel: document.getElementById("presenceRoomLabel"),
    presenceRoomCount: document.getElementById("presenceRoomCount"),
    presenceTabCount: document.getElementById("presenceTabCount"),
    edgeTransport: document.getElementById("edgeTransport"),
    edgeProtocol: document.getElementById("edgeProtocol"),
    edgeCfStatus: document.getElementById("edgeCfStatus"),
    edgeEndpoint: document.getElementById("edgeEndpoint"),
    edgeSessionId: document.getElementById("edgeSessionId"),
    frameLog: document.getElementById("frameLog"),
    joinModal: document.getElementById("joinModal"),
    joinForm: document.getElementById("joinForm"),
    displayNameInput: document.getElementById("displayNameInput"),
    colorPicker: document.getElementById("colorPicker"),
    initialRoomSelect: document.getElementById("initialRoomSelect"),
    transportSelect: document.getElementById("transportSelect"),
    newRoomModal: document.getElementById("newRoomModal"),
    newRoomForm: document.getElementById("newRoomForm"),
    newRoomNameInput: document.getElementById("newRoomNameInput"),
    newRoomDescInput: document.getElementById("newRoomDescInput"),
    newRoomError: document.getElementById("newRoomError"),
    renameModal: document.getElementById("renameModal"),
    renameForm: document.getElementById("renameForm"),
    renameInput: document.getElementById("renameInput"),
    runProbeBtn: document.getElementById("runProbeBtn"),
    probeResults: document.getElementById("probeResults")
};

// ==========================================================================
// Initialization
// ==========================================================================
async function init() {
    applySavedTheme();
    buildColorPicker();
    buildEmojiPopover();
    bindUIEvents();
    await fetchRooms();
    await fetchInitialMetrics();

    if (state.displayName) {
        el.displayNameInput.value = state.displayName;
        el.joinModal.classList.add("hidden");
        updateProfileCard();
        connect();
    } else {
        el.displayNameInput.value = pickRandomHandle();
        el.displayNameInput.focus();
        el.displayNameInput.select();
    }
}

function applySavedTheme() {
    const saved = localStorage.getItem("pulsechat.theme") || "dark";
    document.documentElement.setAttribute("data-theme", saved);
}

function buildColorPicker() {
    el.colorPicker.innerHTML = "";
    for (const color of AVATAR_PALETTE) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `color-swatch${color === state.avatarColor ? " selected" : ""}`;
        btn.style.background = color;
        btn.setAttribute("aria-label", `Select color ${color}`);
        btn.addEventListener("click", () => {
            state.avatarColor = color;
            el.colorPicker.querySelectorAll(".color-swatch").forEach(s => s.classList.remove("selected"));
            btn.classList.add("selected");
        });
        el.colorPicker.appendChild(btn);
    }
}

function buildEmojiPopover() {
    el.emojiPopover.innerHTML = EMOJI_PICKER_LIST
        .map(emoji => `<button type="button" class="emoji-choice" data-emoji="${emoji}">${emoji}</button>`)
        .join("");
    el.emojiPopover.querySelectorAll("[data-emoji]").forEach(btn => {
        btn.addEventListener("click", () => {
            insertAtCursor(el.messageInput, btn.dataset.emoji);
            el.emojiPopover.classList.add("hidden");
            updateCharCounter();
            el.messageInput.focus();
        });
    });
}

function pickRandomHandle() {
    const base = RANDOM_HANDLES[Math.floor(Math.random() * RANDOM_HANDLES.length)];
    const num = Math.floor(10 + Math.random() * 89);
    return `${base}${num}`;
}

// ==========================================================================
// WebSocket / STOMP Connection Lifecycle
// ==========================================================================
function connect() {
    if (state.stompClient && state.stompClient.active) {
        return;
    }
    state.manualDisconnect = false;
    setConnectionState("reconnecting", "Connecting…");

    const isSecure = window.location.protocol === "https:";
    const wsScheme = isSecure ? "wss" : "ws";
    const nativeUrl = `${wsScheme}://${window.location.host}/ws`;
    const sockJsUrl = `${window.location.origin}/ws-sockjs`;
    const useSockJs = state.transport === "sockjs";

    const clientConfig = {
        connectHeaders: {
            "X-Display-Name": state.displayName,
            "X-Avatar-Color": state.avatarColor,
            "X-Client-Transport": useSockJs ? "sockjs" : "native"
        },
        reconnectDelay: 2500,
        heartbeatIncoming: 10000,
        heartbeatOutgoing: 10000,
        onConnect: (frame) => onStompConnect(frame, useSockJs, isSecure),
        onStompError: (frame) => {
            const msg = frame.headers["message"] || "STOMP broker error";
            logFrame("SYS", "ERROR", "", msg);
            showToast(msg, "error");
        },
        onWebSocketClose: () => {
            state.connected = false;
            if (!state.manualDisconnect) {
                setConnectionState("reconnecting", "Reconnecting…");
                logFrame("SYS", "CLOSE", useSockJs ? "/ws-sockjs" : "/ws", "Connection closed — retrying");
            } else {
                setConnectionState("disconnected", "Disconnected");
            }
        }
    };

    if (useSockJs && typeof window.SockJS === "function") {
        clientConfig.webSocketFactory = () => new window.SockJS(sockJsUrl);
    } else {
        if (useSockJs) {
            showToast("SockJS unavailable — falling back to Native WebSocket", "info");
            state.transport = "native";
        }
        clientConfig.brokerURL = nativeUrl;
    }

    const client = new window.StompJs.Client(clientConfig);
    state.stompClient = client;

    el.edgeEndpoint.textContent = useSockJs ? "/ws-sockjs" : "/ws";
    el.edgeTransport.textContent = useSockJs ? "SockJS" : "Native WS";
    el.edgeProtocol.textContent = wsScheme.toUpperCase();
    el.protocolChip.textContent = wsScheme.toUpperCase();

    logFrame("OUT", "CONNECT", useSockJs ? "/ws-sockjs" : "/ws", `user=${state.displayName}`);
    client.activate();
}

function disconnect() {
    state.manualDisconnect = true;
    state.connected = false;
    state.activeSubs.clear();
    if (state.stompClient) {
        logFrame("OUT", "DISCONNECT", "", "Manual disconnect");
        state.stompClient.deactivate();
        state.stompClient = null;
    }
    setConnectionState("disconnected", "Disconnected");
    showToast("Disconnected from PulseChat", "info");
}

function onStompConnect(frame, useSockJs, isSecure) {
    state.connected = true;
    state.activeSubs.clear();

    // Spring STOMP CONNECTED frame includes user-name header set to our ephemeral sessionId
    state.mySessionId = frame.headers["user-name"] || null;
    el.edgeSessionId.textContent = shortSessionId(state.mySessionId);

    const statusLabel = isSecure ? "Live · Secure" : "Live";
    setConnectionState("connected", statusLabel);
    logFrame("IN", "CONNECTED", `session=${shortSessionId(state.mySessionId)}`, useSockJs ? "SockJS" : "Native WS");

    // Global subscriptions
    subscribeGlobal("/topic/rooms", (body) => {
        const rooms = JSON.parse(body);
        state.rooms = rooms;
        syncRoomSelect();
        renderRooms();
    });

    subscribeGlobal("/topic/metrics", (body) => {
        const snap = JSON.parse(body);
        updateTelemetryUI(snap);
        syncSubscriberCountsFromMetrics(snap.subscribersByRoom || {});
    });

    subscribeGlobal("/user/queue/pong", (body) => {
        handlePong(JSON.parse(body));
    });

    // Switch into active room (subscribes to room messages, presence, typing)
    switchRoom(state.currentRoomId, true);
    refreshEdgeInfo();
}

async function refreshEdgeInfo() {
    try {
        const res = await fetch("/api/sessions");
        if (!res.ok) return;
        const sessions = await res.json();
        const mine = sessions.find(s => s.sessionId === state.mySessionId);
        if (mine) {
            el.edgeProtocol.textContent = mine.protocol || el.edgeProtocol.textContent;
            el.protocolChip.textContent = mine.cloudflareProxied ? `${mine.protocol}·CF` : (mine.protocol || "WS");
            el.edgeCfStatus.textContent = mine.cloudflareProxied
                ? `Proxied (${mine.cfRay ? mine.cfRay.slice(0, 8) : "CF"})`
                : "Direct / Local";
            el.edgeCfStatus.classList.toggle("text-emerald", Boolean(mine.cloudflareProxied));
        }
    } catch {
        // Non-critical diagnostic call
    }
}

function subscribeGlobal(destination, handler) {
    if (!state.stompClient || !state.connected) return;
    const sub = state.stompClient.subscribe(destination, (message) => {
        logFrame("IN", "MESSAGE", destination, `${message.body.length} B`);
        handler(message.body);
    });
    state.activeSubs.set(destination, sub);
    logFrame("OUT", "SUBSCRIBE", destination, "");
}

// ==========================================================================
// Room Management & Subscriptions
// ==========================================================================
async function fetchRooms() {
    try {
        const res = await fetch("/api/rooms");
        if (!res.ok) return;
        state.rooms = await res.json();
        if (!state.rooms.some(r => r.id === state.currentRoomId) && state.rooms.length > 0) {
            state.currentRoomId = state.rooms[0].id;
        }
        syncRoomSelect();
        renderRooms();
    } catch {
        showToast("Could not load rooms from server", "error");
    }
}

async function fetchInitialMetrics() {
    try {
        const res = await fetch("/api/metrics");
        if (!res.ok) return;
        updateTelemetryUI(await res.json());
    } catch {
        // Ignore on boot
    }
}

async function switchRoom(roomId, forceResubscribe = false) {
    const prevRoomId = state.currentRoomId;
    if (!forceResubscribe && prevRoomId === roomId && state.activeSubs.has(`room:${roomId}`)) {
        return;
    }

    // Unsubscribe from previous room topics so presence rosters stay accurate
    if (prevRoomId && prevRoomId !== roomId) {
        unsubscribeKey(`room:${prevRoomId}`);
        unsubscribeKey(`presence:${prevRoomId}`);
        unsubscribeKey(`typing:${prevRoomId}`);
    } else if (forceResubscribe) {
        unsubscribeKey(`room:${roomId}`);
        unsubscribeKey(`presence:${roomId}`);
        unsubscribeKey(`typing:${roomId}`);
    }

    state.currentRoomId = roomId;
    sessionStorage.setItem("pulsechat.room", roomId);
    state.unreadCounts.set(roomId, 0);
    clearReplyTarget();
    updateRoomHeader();
    renderRooms();
    closeMobileDrawers();

    // Hydrate bounded in-memory history from REST
    try {
        const [histRes, presRes] = await Promise.all([
            fetch(`/api/rooms/${encodeURIComponent(roomId)}/history`),
            fetch(`/api/rooms/${encodeURIComponent(roomId)}/presence`)
        ]);
        if (histRes.ok) {
            state.messagesByRoom.set(roomId, await histRes.json());
        }
        if (presRes.ok) {
            const p = await presRes.json();
            state.presenceByRoom.set(roomId, p.members || []);
            updatePresenceUI();
        }
    } catch {
        // Proceed with live stream
    }

    renderCurrentMessages(true);
    updateTypingUI();

    if (!state.connected || !state.stompClient) return;

    const msgTopic = `/topic/rooms/${roomId}`;
    const presTopic = `/topic/rooms/${roomId}/presence`;
    const typingTopic = `/topic/rooms/${roomId}/typing`;

    state.activeSubs.set(`room:${roomId}`, state.stompClient.subscribe(msgTopic, (frame) => {
        const payload = JSON.parse(frame.body);
        logFrame("IN", "MESSAGE", msgTopic, `${payload.type} · ${frame.body.length} B`);
        handleIncomingRoomMessage(roomId, payload);
    }));
    logFrame("OUT", "SUBSCRIBE", msgTopic, "");

    state.activeSubs.set(`presence:${roomId}`, state.stompClient.subscribe(presTopic, (frame) => {
        const ev = JSON.parse(frame.body);
        state.presenceByRoom.set(roomId, ev.members || []);
        const room = state.rooms.find(r => r.id === roomId);
        if (room) room.subscriberCount = ev.subscriberCount;
        if (roomId === state.currentRoomId) {
            updatePresenceUI();
            updateRoomHeader();
        }
        renderRooms();
    }));

    state.activeSubs.set(`typing:${roomId}`, state.stompClient.subscribe(typingTopic, (frame) => {
        handleTypingEvent(JSON.parse(frame.body));
    }));

    el.messageInput.placeholder = `Message #${roomId} — Enter to broadcast, Shift+Enter for new line`;
    el.messageInput.focus();
}

function unsubscribeKey(key) {
    const sub = state.activeSubs.get(key);
    if (sub) {
        try {
            sub.unsubscribe();
            logFrame("OUT", "UNSUBSCRIBE", key, "");
        } catch {
            // Already closed
        }
        state.activeSubs.delete(key);
    }
}

function handleIncomingRoomMessage(roomId, msg) {
    const list = state.messagesByRoom.get(roomId) || [];

    if (msg.type === "REACTION") {
        const target = list.find(m => m.id === msg.id);
        if (target) {
            target.reactions = msg.reactions || {};
            if (roomId === state.currentRoomId) {
                renderCurrentMessages(false);
            }
        }
        return;
    }

    list.push(msg);
    if (list.length > 250) {
        list.shift();
    }
    state.messagesByRoom.set(roomId, list);

    if (msg.type === "CHAT" && msg.senderSessionId === state.mySessionId && typeof msg.serverDispatchMicros === "number") {
        el.lastDispatchMeta.textContent = `Last broadcast dispatched in ${formatLatencyBadge(msg.serverDispatchMicros)} (in-memory)`;
    }

    if (roomId === state.currentRoomId) {
        const nearBottom = isScrolledNearBottom();
        renderCurrentMessages(nearBottom);
        if (!nearBottom) {
            el.jumpBottomBtn.classList.remove("hidden");
        }
    } else if (msg.type === "CHAT") {
        state.unreadCounts.set(roomId, (state.unreadCounts.get(roomId) || 0) + 1);
        renderRooms();
    }
}

function handleTypingEvent(ev) {
    if (!ev || ev.sessionId === state.mySessionId) return;
    const roomId = ev.roomId;
    let map = state.typingUsers.get(roomId);
    if (!map) {
        map = new Map();
        state.typingUsers.set(roomId, map);
    }
    if (map.has(ev.sender)) {
        clearTimeout(map.get(ev.sender));
        map.delete(ev.sender);
    }
    if (ev.typing) {
        const timeout = setTimeout(() => {
            map.delete(ev.sender);
            if (roomId === state.currentRoomId) updateTypingUI();
        }, 3500);
        map.set(ev.sender, timeout);
    }
    if (roomId === state.currentRoomId) {
        updateTypingUI();
    }
}

function syncSubscriberCountsFromMetrics(map) {
    let changed = false;
    for (const room of state.rooms) {
        const count = map[room.id] ?? 0;
        if (room.subscriberCount !== count) {
            room.subscriberCount = count;
            changed = true;
        }
    }
    if (changed) {
        renderRooms();
        updateRoomHeader();
    }
}

// ==========================================================================
// Outbound STOMP Actions
// ==========================================================================
function sendMessage() {
    const content = el.messageInput.value.trim();
    if (!content) return;
    if (!state.connected || !state.stompClient) {
        showToast("Not connected — reconnecting…", "error");
        return;
    }

    const payload = {
        content,
        sender: state.displayName,
        replyToId: state.replyTarget ? state.replyTarget.id : null
    };
    const dest = `/app/rooms/${state.currentRoomId}/send`;
    state.stompClient.publish({
        destination: dest,
        body: JSON.stringify(payload)
    });
    logFrame("OUT", "SEND", dest, `${content.length} chars`);

    el.messageInput.value = "";
    el.messageInput.style.height = "auto";
    updateCharCounter();
    clearReplyTarget();
    sendTyping(false);
}

function sendReaction(messageId, emoji) {
    if (!state.connected || !state.stompClient) return;
    const dest = `/app/rooms/${state.currentRoomId}/react`;
    state.stompClient.publish({
        destination: dest,
        body: JSON.stringify({ messageId, emoji, roomId: state.currentRoomId })
    });
    logFrame("OUT", "SEND", dest, emoji);
}

function sendTyping(typing) {
    if (!state.connected || !state.stompClient) return;
    if (typing === state.isTypingSent) return;
    state.isTypingSent = typing;
    state.stompClient.publish({
        destination: `/app/rooms/${state.currentRoomId}/typing`,
        body: JSON.stringify({ roomId: state.currentRoomId, sender: state.displayName, typing })
    });
}

function runLatencyProbe() {
    if (!state.connected || !state.stompClient) {
        showToast("Connect first to run the latency probe", "error");
        return;
    }
    if (state.probeActive) return;

    state.probeActive = true;
    state.probeResults = [];
    state.probePending.clear();
    el.runProbeBtn.disabled = true;
    el.runProbeBtn.textContent = "Probing…";
    el.probeResults.classList.remove("hidden");

    let seq = 1;
    const interval = setInterval(() => {
        if (seq > state.probeTotal || !state.connected) {
            clearInterval(interval);
            setTimeout(finalizeProbe, 400);
            return;
        }
        const nowPerf = performance.now();
        state.probePending.set(seq, nowPerf);
        state.stompClient.publish({
            destination: "/app/ping",
            body: JSON.stringify({ seq, clientSentMs: Date.now() })
        });
        seq++;
    }, 35);
}

function handlePong(pong) {
    const startPerf = state.probePending.get(pong.seq);
    if (startPerf === undefined) return;
    state.probePending.delete(pong.seq);
    const rttMs = performance.now() - startPerf;
    state.probeResults.push({
        rttMs,
        serverMicros: pong.serverDispatchMicros ?? 0
    });
    if (state.probeResults.length >= state.probeTotal) {
        finalizeProbe();
    }
}

function finalizeProbe() {
    if (!state.probeActive) return;
    state.probeActive = false;
    el.runProbeBtn.disabled = false;
    el.runProbeBtn.textContent = "Run Probe";

    if (state.probeResults.length === 0) {
        showToast("No pong responses received", "error");
        return;
    }
    const rtts = state.probeResults.map(r => r.rttMs);
    const serverUs = state.probeResults.map(r => r.serverMicros);
    const avgRtt = rtts.reduce((a, b) => a + b, 0) / rtts.length;
    const avgUs = serverUs.reduce((a, b) => a + b, 0) / serverUs.length;
    const minRtt = Math.min(...rtts);
    const maxRtt = Math.max(...rtts);

    document.getElementById("probeServerAvg").textContent = formatLatencyBadge(avgUs);
    document.getElementById("probeRttAvg").textContent = `${avgRtt.toFixed(2)} ms`;
    document.getElementById("probeRttRange").textContent = `${minRtt.toFixed(1)} / ${maxRtt.toFixed(1)} ms`;
    document.getElementById("probeCount").textContent = `${state.probeResults.length} / ${state.probeTotal}`;
    showToast(`Probe complete — server dispatch avg ${formatLatencyBadge(avgUs)}`, "success");
}

// ==========================================================================
// UI Updates
// ==========================================================================
function renderRooms() {
    renderRoomList(el.roomList, {
        rooms: state.rooms,
        currentRoomId: state.currentRoomId,
        unreadCounts: state.unreadCounts,
        onSelect: (roomId) => switchRoom(roomId)
    });
}

function syncRoomSelect() {
    const prev = el.initialRoomSelect.value;
    el.initialRoomSelect.innerHTML = state.rooms
        .map(r => `<option value="${r.id}">#${r.name}</option>`)
        .join("");
    if (state.rooms.some(r => r.id === prev)) {
        el.initialRoomSelect.value = prev;
    }
}

function updateRoomHeader() {
    const room = state.rooms.find(r => r.id === state.currentRoomId);
    el.currentRoomName.textContent = room ? room.name : state.currentRoomId;
    el.currentRoomDesc.textContent = room ? room.description : "";
    const count = room ? room.subscriberCount : (state.presenceByRoom.get(state.currentRoomId)?.length || 0);
    el.currentRoomSubscribers.textContent = `${count} online`;
    el.presenceRoomLabel.textContent = room ? room.name : state.currentRoomId;
}

function renderCurrentMessages(scrollToBottom) {
    const msgs = state.messagesByRoom.get(state.currentRoomId) || [];
    renderMessages(el.messageList, {
        messages: msgs,
        myName: state.displayName,
        mySessionId: state.mySessionId,
        searchQuery: state.searchQuery,
        onReact: sendReaction,
        onReply: setReplyTarget
    });
    if (scrollToBottom) {
        el.messageViewport.scrollTop = el.messageViewport.scrollHeight;
        el.jumpBottomBtn.classList.add("hidden");
    }
}

function updatePresenceUI() {
    const members = state.presenceByRoom.get(state.currentRoomId) || [];
    el.presenceRoomCount.textContent = String(members.length);
    el.presenceTabCount.textContent = String(members.length);
    el.currentRoomSubscribers.textContent = `${members.length} online`;
    renderPresenceList(el.presenceList, {
        members,
        mySessionId: state.mySessionId
    });
}

function updateTypingUI() {
    const map = state.typingUsers.get(state.currentRoomId);
    const names = map ? Array.from(map.keys()) : [];
    if (names.length === 0) {
        el.typingDots.classList.add("hidden");
        el.typingText.textContent = "";
        return;
    }
    el.typingDots.classList.remove("hidden");
    if (names.length === 1) {
        el.typingText.textContent = `${names[0]} is typing…`;
    } else if (names.length === 2) {
        el.typingText.textContent = `${names[0]} and ${names[1]} are typing…`;
    } else {
        el.typingText.textContent = `${names.slice(0, 2).join(", ")} and ${names.length - 2} others are typing…`;
    }
}

function updateProfileCard() {
    el.profileAvatar.textContent = initials(state.displayName);
    el.profileAvatar.style.background = state.avatarColor;
    el.profileName.textContent = state.displayName;
    el.profileTransport.textContent = state.transport === "sockjs" ? "SockJS Fallback" : "Native WS";
}

function setConnectionState(kind, label) {
    el.connectionBanner.className = `connection-pill state-${kind}`;
    el.connectionLabel.textContent = label;
    el.sendBtn.disabled = kind !== "connected";
}

function setReplyTarget(msg) {
    state.replyTarget = msg;
    el.replyBannerSender.textContent = msg.sender;
    el.replyBannerPreview.textContent = msg.content;
    el.replyBanner.classList.remove("hidden");
    el.messageInput.focus();
}

function clearReplyTarget() {
    state.replyTarget = null;
    el.replyBanner.classList.add("hidden");
}

function updateCharCounter() {
    el.charCounter.textContent = `${el.messageInput.value.length} / 2000`;
}

function isScrolledNearBottom() {
    const v = el.messageViewport;
    return v.scrollHeight - v.scrollTop - v.clientHeight < 90;
}

function insertAtCursor(textarea, text) {
    const start = textarea.selectionStart;
    const end = textarea.selectionEnd;
    textarea.value = textarea.value.slice(0, start) + text + textarea.value.slice(end);
    textarea.selectionStart = textarea.selectionEnd = start + text.length;
}

function logFrame(direction, command, destination, detail) {
    appendFrameLog(el.frameLog, { direction, command, destination, detail });
}

function closeMobileDrawers() {
    el.leftSidebar.classList.remove("mobile-open");
    el.rightInspector.classList.remove("mobile-open");
    el.mobileBackdrop.classList.add("hidden");
}

// ==========================================================================
// Event Bindings
// ==========================================================================
function bindUIEvents() {
    // Onboarding Join Form
    document.getElementById("randomNameBtn").addEventListener("click", () => {
        el.displayNameInput.value = pickRandomHandle();
    });

    el.joinForm.addEventListener("submit", (e) => {
        e.preventDefault();
        const name = el.displayNameInput.value.trim();
        if (!name) return;
        state.displayName = name;
        state.currentRoomId = el.initialRoomSelect.value || "general";
        state.transport = el.transportSelect.value || "native";

        sessionStorage.setItem("pulsechat.name", state.displayName);
        sessionStorage.setItem("pulsechat.color", state.avatarColor);
        sessionStorage.setItem("pulsechat.transport", state.transport);
        sessionStorage.setItem("pulsechat.room", state.currentRoomId);

        el.joinModal.classList.add("hidden");
        updateProfileCard();
        connect();
    });

    // Composer submission & auto-resize
    el.composerForm.addEventListener("submit", (e) => {
        e.preventDefault();
        sendMessage();
    });

    el.messageInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault();
            sendMessage();
        }
    });

    el.messageInput.addEventListener("input", () => {
        el.messageInput.style.height = "auto";
        el.messageInput.style.height = `${Math.min(el.messageInput.scrollHeight, 132)}px`;
        updateCharCounter();

        sendTyping(true);
        clearTimeout(state.typingTimer);
        state.typingTimer = setTimeout(() => sendTyping(false), 2000);
    });

    // Reply cancel
    document.getElementById("cancelReplyBtn").addEventListener("click", clearReplyTarget);

    // Emoji picker toggle
    el.emojiBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        el.emojiPopover.classList.toggle("hidden");
    });
    document.addEventListener("click", (e) => {
        if (!el.emojiPopover.contains(e.target) && e.target !== el.emojiBtn) {
            el.emojiPopover.classList.add("hidden");
        }
    });

    // Search filter
    el.messageSearchInput.addEventListener("input", (e) => {
        state.searchQuery = e.target.value;
        renderCurrentMessages(false);
    });

    // Scroll detection for jump-to-bottom button
    el.messageViewport.addEventListener("scroll", () => {
        if (isScrolledNearBottom()) {
            el.jumpBottomBtn.classList.add("hidden");
        }
    });
    el.jumpBottomBtn.addEventListener("click", () => {
        el.messageViewport.scrollTop = el.messageViewport.scrollHeight;
        el.jumpBottomBtn.classList.add("hidden");
    });

    // Theme toggle
    document.getElementById("themeToggleBtn").addEventListener("click", () => {
        const cur = document.documentElement.getAttribute("data-theme") === "light" ? "dark" : "light";
        document.documentElement.setAttribute("data-theme", cur);
        localStorage.setItem("pulsechat.theme", cur);
    });

    // Open a second tab hint for instant demoing
    document.getElementById("newTabHintBtn").addEventListener("click", () => {
        window.open(window.location.href, "_blank", "noopener");
        showToast("Opened a second tab — pick another name to chat live!", "info");
    });

    // Inspector toggle (desktop collapse / mobile drawer)
    document.getElementById("toggleInspectorBtn").addEventListener("click", (e) => {
        if (window.innerWidth <= 1120) {
            el.rightInspector.classList.toggle("mobile-open");
            el.mobileBackdrop.classList.toggle("hidden", !el.rightInspector.classList.contains("mobile-open"));
        } else {
            const collapsed = el.appShell.classList.toggle("inspector-collapsed");
            e.currentTarget.classList.toggle("active", !collapsed);
        }
    });

    // Mobile left/right drawers
    document.getElementById("openLeftBtn").addEventListener("click", () => {
        el.leftSidebar.classList.add("mobile-open");
        el.mobileBackdrop.classList.remove("hidden");
    });
    document.getElementById("closeLeftBtn").addEventListener("click", closeMobileDrawers);
    document.getElementById("closeRightBtn").addEventListener("click", closeMobileDrawers);
    el.mobileBackdrop.addEventListener("click", closeMobileDrawers);

    // Inspector tabs
    document.querySelectorAll(".inspector-tab").forEach(tab => {
        tab.addEventListener("click", () => {
            const target = tab.dataset.tab;
            document.querySelectorAll(".inspector-tab").forEach(t => {
                t.classList.toggle("active", t === tab);
                t.setAttribute("aria-selected", t === tab ? "true" : "false");
            });
            document.querySelectorAll(".inspector-panel").forEach(p => {
                p.classList.toggle("active", p.id === `tab-${target}`);
            });
        });
    });

    // Disconnect / Reconnect
    document.getElementById("toggleConnectBtn").addEventListener("click", () => {
        if (state.connected) {
            disconnect();
        } else {
            connect();
        }
    });

    // Create custom ephemeral room modal
    document.getElementById("openNewRoomBtn").addEventListener("click", () => {
        el.newRoomError.classList.add("hidden");
        el.newRoomNameInput.value = "";
        el.newRoomDescInput.value = "";
        el.newRoomModal.classList.remove("hidden");
        el.newRoomNameInput.focus();
    });
    document.getElementById("closeNewRoomModal").addEventListener("click", () => el.newRoomModal.classList.add("hidden"));
    document.getElementById("cancelNewRoomBtn").addEventListener("click", () => el.newRoomModal.classList.add("hidden"));

    el.newRoomForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        el.newRoomError.classList.add("hidden");
        try {
            const res = await fetch("/api/rooms", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    name: el.newRoomNameInput.value.trim(),
                    description: el.newRoomDescInput.value.trim()
                })
            });
            const data = await res.json();
            if (!res.ok) {
                el.newRoomError.textContent = data.error || "Could not create channel";
                el.newRoomError.classList.remove("hidden");
                return;
            }
            el.newRoomModal.classList.add("hidden");
            await fetchRooms();
            switchRoom(data.id);
            showToast(`Created ephemeral channel #${data.name}`, "success");
        } catch {
            el.newRoomError.textContent = "Network error while creating channel";
            el.newRoomError.classList.remove("hidden");
        }
    });

    // Rename modal
    document.getElementById("renameBtn").addEventListener("click", () => {
        el.renameInput.value = state.displayName;
        el.renameModal.classList.remove("hidden");
        el.renameInput.focus();
        el.renameInput.select();
    });
    document.getElementById("closeRenameModal").addEventListener("click", () => el.renameModal.classList.add("hidden"));
    document.getElementById("cancelRenameBtn").addEventListener("click", () => el.renameModal.classList.add("hidden"));

    el.renameForm.addEventListener("submit", (e) => {
        e.preventDefault();
        const next = el.renameInput.value.trim();
        if (!next) return;
        state.displayName = next;
        sessionStorage.setItem("pulsechat.name", next);
        updateProfileCard();
        el.renameModal.classList.add("hidden");
        if (state.connected && state.stompClient) {
            state.stompClient.publish({
                destination: "/app/session/rename",
                body: JSON.stringify({ displayName: next })
            });
            logFrame("OUT", "SEND", "/app/session/rename", next);
        }
        renderCurrentMessages(false);
        showToast(`Renamed to ${next}`, "success");
    });

    // Telemetry probe & frame log clear
    el.runProbeBtn.addEventListener("click", runLatencyProbe);
    document.getElementById("clearFramesBtn").addEventListener("click", () => {
        el.frameLog.innerHTML = "";
    });
}

init();
