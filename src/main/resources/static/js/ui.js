/**
 * Pure UI rendering & formatting helpers for PulseChat.
 * All user-supplied strings are strictly HTML-escaped prior to markup injection.
 */

export const QUICK_REACTIONS = ["👍", "🔥", "🚀", "❤️", "😂", "⚡"];

export const EMOJI_PICKER_LIST = [
    "😀", "😄", "😂", "🤣", "😊", "😎", "🤩", "🥳",
    "👍", "👏", "🙌", "🔥", "🚀", "⚡", "💯", "✨",
    "❤️", "💜", "💙", "💚", "🎯", "🛠️", "💻", "📡",
    "🌐", "🔒", "📈", "⏱️", "🎉", "🤔", "👀", "☕"
];

export const AVATAR_PALETTE = [
    "#6366f1", "#06b6d4", "#10b981", "#f59e0b",
    "#ef4444", "#ec4899", "#8b5cf6", "#14b8a6",
    "#f97316", "#3b82f6"
];

export const RANDOM_HANDLES = [
    "ByteRunner", "SocketNinja", "PulseDev", "CloudScout",
    "EdgePilot", "FrameSmith", "NetSurfer", "LatencyZero",
    "SpringCraft", "ThreadPool", "PacketFlow", "KernelOps"
];

export function escapeHtml(str) {
    if (str === null || str === undefined) return "";
    return String(str)
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#039;");
}

export function formatMessageContent(raw, myName) {
    let html = escapeHtml(raw);
    // Inline code backticks `...`
    html = html.replace(/`([^`\n]+)`/g, "<code>$1</code>");
    // Highlight @mentions
    html = html.replace(/(^|\s)(@[A-Za-z0-9_.-]{2,24})/g, (match, prefix, handle) => {
        const isMe = myName && handle.slice(1).toLowerCase() === myName.toLowerCase();
        return `${prefix}<span class="mention-pill"${isMe ? ' style="background:rgba(245,158,11,0.22);color:#fbbf24;"' : ""}>${handle}</span>`;
    });
    return html;
}

export function formatTime(epochMs) {
    if (!epochMs) return "";
    const d = new Date(epochMs);
    return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
}

export function formatTimeWithSeconds(epochMs) {
    const d = new Date(epochMs || Date.now());
    return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

export function formatLatencyBadge(micros) {
    if (micros === null || micros === undefined || Number.isNaN(micros)) return "";
    if (micros >= 1000) {
        return `${(micros / 1000).toFixed(2)} ms`;
    }
    return `${micros.toFixed(0)} µs`;
}

export function initials(name) {
    if (!name) return "?";
    const parts = name.trim().split(/\s+/);
    if (parts.length >= 2) {
        return (parts[0][0] + parts[1][0]).toUpperCase();
    }
    return name.slice(0, 2).toUpperCase();
}

export function shortSessionId(id) {
    if (!id) return "—";
    return id.length > 8 ? id.slice(0, 8) : id;
}

export function showToast(message, type = "info") {
    const container = document.getElementById("toastContainer");
    if (!container) return;
    const el = document.createElement("div");
    el.className = `toast ${type}`;
    el.textContent = message;
    container.appendChild(el);
    setTimeout(() => {
        el.style.opacity = "0";
        el.style.transition = "opacity 0.25s";
        setTimeout(() => el.remove(), 260);
    }, 3200);
}

export function renderRoomList(container, { rooms, currentRoomId, unreadCounts, onSelect }) {
    container.innerHTML = "";
    for (const room of rooms) {
        const btn = document.createElement("button");
        btn.className = `room-item${room.id === currentRoomId ? " active" : ""}`;
        btn.type = "button";
        btn.title = room.description || room.name;

        const unread = unreadCounts.get(room.id) || 0;
        const badges = [];
        if (!room.defaultRoom) {
            badges.push(`<span class="ephemeral-dot" title="Ephemeral room">temp</span>`);
        }
        if (room.subscriberCount > 0) {
            badges.push(`<span class="room-sub-count">${room.subscriberCount}</span>`);
        }
        if (unread > 0) {
            badges.push(`<span class="unread-badge">${unread > 99 ? "99+" : unread}</span>`);
        }

        btn.innerHTML = `
            <span class="room-item-hash">#</span>
            <span class="room-item-name">${escapeHtml(room.name)}</span>
            <span class="room-item-badges">${badges.join("")}</span>
        `;
        btn.addEventListener("click", () => onSelect(room.id));
        container.appendChild(btn);
    }
}

export function renderMessages(container, { messages, myName, mySessionId, searchQuery, onReact, onReply }) {
    const q = (searchQuery || "").trim().toLowerCase();
    const filtered = q
        ? messages.filter(m =>
            (m.content || "").toLowerCase().includes(q) ||
            (m.sender || "").toLowerCase().includes(q)
        )
        : messages;

    if (filtered.length === 0) {
        container.innerHTML = `
            <div class="empty-room">
                <h3>${q ? "No matching messages" : "Channel is quiet"}</h3>
                <p>${q ? "Try clearing your search filter." : "Send the first real-time message — broadcasts travel in-memory in sub-millisecond dispatch time."}</p>
            </div>
        `;
        return;
    }

    const fragment = document.createDocumentFragment();
    let prev = null;

    for (const msg of filtered) {
        if (msg.type === "JOIN" || msg.type === "LEAVE" || msg.type === "SYSTEM" || msg.type === "RENAME") {
            const row = document.createElement("div");
            row.className = "system-event";
            row.innerHTML = `
                <span class="system-pill type-${escapeHtml(msg.type)}">
                    <span>${escapeHtml(msg.content)}</span>
                    <span class="msg-time">${formatTime(msg.timestamp)}</span>
                </span>
            `;
            fragment.appendChild(row);
            prev = null;
            continue;
        }

        const isOwn = (mySessionId && msg.senderSessionId === mySessionId) || msg.sender === myName;
        const grouped = prev
            && prev.type === "CHAT"
            && prev.sender === msg.sender
            && (msg.timestamp - prev.timestamp) < 180_000
            && !msg.replyToId;

        const isMentioned = myName && !isOwn &&
            (msg.content || "").toLowerCase().includes(`@${myName.toLowerCase()}`);

        const row = document.createElement("div");
        row.className = `msg-row${isOwn ? " own" : ""}${grouped ? " grouped" : ""}${isMentioned ? " highlight-mention" : ""}`;
        row.dataset.messageId = msg.id;

        const replyHtml = msg.replyToId ? `
            <div class="msg-reply-ref" title="Replying to ${escapeHtml(msg.replyToSender || "")}">
                <strong>↩ ${escapeHtml(msg.replyToSender || "message")}</strong>
                <span>${escapeHtml(msg.replyToPreview || "")}</span>
            </div>
        ` : "";

        const latencyHtml = (typeof msg.serverDispatchMicros === "number")
            ? `<span class="msg-latency" title="Server in-memory dispatch time">${formatLatencyBadge(msg.serverDispatchMicros)}</span>`
            : "";

        const reactionsHtml = buildReactionsHtml(msg, myName);

        const quickActionsHtml = QUICK_REACTIONS
            .map(emoji => `<button type="button" class="msg-action-btn" data-react="${emoji}" title="React ${emoji}">${emoji}</button>`)
            .join("");

        row.innerHTML = `
            <div class="msg-avatar-slot">
                <div class="avatar avatar-md" style="background: ${escapeHtml(msg.avatarColor || "#6366f1")};">${escapeHtml(initials(msg.sender))}</div>
            </div>
            <div class="msg-body">
                <div class="msg-header">
                    <span class="msg-sender">${escapeHtml(msg.sender)}</span>
                    ${isOwn ? `<span class="msg-you-badge">YOU</span>` : ""}
                    <span class="msg-time" title="${new Date(msg.timestamp).toLocaleString()}">${formatTime(msg.timestamp)}</span>
                    ${latencyHtml}
                </div>
                ${replyHtml}
                <div class="msg-content">${formatMessageContent(msg.content, myName)}</div>
                ${reactionsHtml}
            </div>
            <div class="msg-actions">
                ${quickActionsHtml}
                <button type="button" class="msg-action-btn" data-reply="1" title="Reply">↩</button>
            </div>
        `;

        row.querySelectorAll("[data-react]").forEach(btn => {
            btn.addEventListener("click", () => onReact(msg.id, btn.dataset.react));
        });
        row.querySelector("[data-reply]")?.addEventListener("click", () => onReply(msg));

        fragment.appendChild(row);
        prev = msg;
    }

    container.innerHTML = "";
    container.appendChild(fragment);
}

function buildReactionsHtml(msg, myName) {
    const reactions = msg.reactions || {};
    const entries = Object.entries(reactions).filter(([, users]) => Array.isArray(users) && users.length > 0);
    if (entries.length === 0) return "";

    const chips = entries.map(([emoji, users]) => {
        const reacted = myName && users.includes(myName);
        const tooltip = users.join(", ");
        return `<button type="button" class="reaction-chip${reacted ? " reacted" : ""}" data-react="${escapeHtml(emoji)}" title="${escapeHtml(tooltip)}">
            <span>${escapeHtml(emoji)}</span>
            <span class="reaction-count">${users.length}</span>
        </button>`;
    }).join("");

    return `<div class="msg-reactions">${chips}</div>`;
}

export function renderPresenceList(container, { members, mySessionId }) {
    if (!members || members.length === 0) {
        container.innerHTML = `<div class="muted" style="font-size:12px;padding:6px 2px;">No active sessions in this channel yet.</div>`;
        return;
    }
    container.innerHTML = members.map(m => {
        const isMe = mySessionId && m.sessionId === mySessionId;
        const transportTag = m.transport === "SockJS" ? "SockJS" : "WS";
        return `
            <div class="presence-item">
                <div class="avatar avatar-sm" style="background: ${escapeHtml(m.avatarColor || "#6366f1")};">${escapeHtml(initials(m.displayName))}</div>
                <div class="presence-info">
                    <div class="presence-name">
                        <span>${escapeHtml(m.displayName)}</span>
                        ${isMe ? `<span class="msg-you-badge">YOU</span>` : ""}
                    </div>
                    <div class="presence-sub">${escapeHtml(transportTag)} · ${escapeHtml(m.protocol || "WS")} · #${shortSessionId(m.sessionId)} · ${m.messageCount || 0} msgs</div>
                </div>
                <span class="presence-online-dot" title="Connected"></span>
            </div>
        `;
    }).join("");
}

export function appendFrameLog(container, { direction, command, destination, detail }) {
    const dirClass = direction === "IN" ? "in" : direction === "OUT" ? "out" : "sys";
    const arrow = direction === "IN" ? "←" : direction === "OUT" ? "→" : "•";
    const entry = document.createElement("div");
    entry.className = "frame-entry";
    entry.innerHTML = `
        <div class="frame-entry-top">
            <span class="frame-cmd ${dirClass}">${arrow} ${escapeHtml(command)}</span>
            <span class="frame-time">${formatTimeWithSeconds(Date.now())}</span>
        </div>
        <div class="frame-dest" title="${escapeHtml(destination || "")}">${escapeHtml(destination || detail || "")}</div>
        ${detail && destination ? `<div class="frame-time">${escapeHtml(detail)}</div>` : ""}
    `;
    container.prepend(entry);
    while (container.children.length > 60) {
        container.removeChild(container.lastChild);
    }
}
