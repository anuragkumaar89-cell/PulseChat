/**
 * Live engine telemetry renderer with SVG latency sparkline & JVM heap bar.
 */

const sparkHistory = [];
const MAX_SPARK_POINTS = 28;

export function updateTelemetryUI(snapshot) {
    if (!snapshot) return;
    const lat = snapshot.dispatchLatency || {};

    setText("metricAvgMicros", (lat.avgMicros ?? 0).toFixed(lat.avgMicros >= 100 ? 0 : 1));
    setText("metricP50", formatMicros(lat.p50Micros));
    setText("metricP95", formatMicros(lat.p95Micros));
    setText("metricP99", formatMicros(lat.p99Micros));
    setText("metricMin", formatMicros(lat.minMicros));
    setText("metricMax", formatMicros(lat.maxMicros));
    setText("metricSamples", String(lat.sampleCount ?? 0));

    const badge = document.getElementById("metricSubMsBadge");
    if (badge) {
        if ((lat.sampleCount ?? 0) === 0) {
            badge.textContent = "Awaiting first STOMP dispatch";
            badge.style.color = "";
        } else if (lat.avgMicros < 1000) {
            badge.textContent = `Sub-millisecond avg (${(lat.avgMicros / 1000).toFixed(3)} ms)`;
            badge.style.color = "#10b981";
        } else {
            badge.textContent = `Avg dispatch ${(lat.avgMicros / 1000).toFixed(2)} ms`;
            badge.style.color = "#f59e0b";
        }
    }

    // Mini sidebar summary
    setText("miniAvgLatency", lat.sampleCount ? formatMicros(lat.avgMicros) : "—");
    setText("miniActiveSessions", String(snapshot.activeSessions ?? 0));

    // KPI counters
    setText("metricSessions", `${snapshot.activeSessions ?? 0} / ${snapshot.peakSessions ?? 0}`);
    setText("metricMessages", String(snapshot.totalMessagesRouted ?? 0));
    setText("metricRate", `${Number(snapshot.messagesPerSecond ?? 0).toFixed(1)}/s`);
    setText("metricUptime", formatUptime(snapshot.uptimeSeconds ?? 0));
    setText("metricConnects", String(snapshot.totalConnections ?? 0));
    setText("metricDisconnects", String(snapshot.totalDisconnects ?? 0));

    // JVM Heap
    const usedMb = (snapshot.heapUsedBytes ?? 0) / (1024 * 1024);
    const maxMb = Math.max(1, (snapshot.heapMaxBytes ?? 1) / (1024 * 1024));
    const pct = Math.min(100, Math.max(2, (usedMb / maxMb) * 100));
    setText("metricHeapText", `${usedMb.toFixed(0)} / ${maxMb.toFixed(0)} MB (${pct.toFixed(0)}%)`);
    const heapBar = document.getElementById("metricHeapBar");
    if (heapBar) heapBar.style.width = `${pct.toFixed(1)}%`;

    // Sparkline update
    if ((lat.sampleCount ?? 0) > 0) {
        sparkHistory.push(Number(lat.lastMicros ?? lat.avgMicros ?? 0));
        if (sparkHistory.length > MAX_SPARK_POINTS) {
            sparkHistory.shift();
        }
        setText("sparklineLatest", formatMicros(lat.lastMicros));
        renderSparkline();
    }
}

function renderSparkline() {
    const line = document.getElementById("sparkLine");
    const area = document.getElementById("sparkArea");
    if (!line || !area || sparkHistory.length < 2) return;

    const width = 260;
    const height = 64;
    const padY = 6;
    const maxVal = Math.max(10, ...sparkHistory) * 1.15;
    const minVal = 0;

    const points = sparkHistory.map((val, idx) => {
        const x = (idx / (sparkHistory.length - 1)) * width;
        const norm = (val - minVal) / (maxVal - minVal);
        const y = height - padY - norm * (height - padY * 2);
        return [x, y];
    });

    const dLine = points
        .map(([x, y], i) => `${i === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`)
        .join(" ");
    const dArea = `${dLine} L${width},${height} L0,${height} Z`;

    line.setAttribute("d", dLine);
    area.setAttribute("d", dArea);
}

function formatMicros(value) {
    if (value === null || value === undefined || Number.isNaN(value)) return "—";
    if (value >= 1000) return `${(value / 1000).toFixed(2)} ms`;
    return `${value.toFixed(value >= 100 ? 0 : 1)} µs`;
}

function formatUptime(seconds) {
    if (seconds < 60) return `${seconds}s`;
    const mins = Math.floor(seconds / 60);
    const secs = seconds % 60;
    if (mins < 60) return `${mins}m ${secs}s`;
    const hrs = Math.floor(mins / 60);
    return `${hrs}h ${mins % 60}m`;
}

function setText(id, value) {
    const el = document.getElementById(id);
    if (el) el.textContent = value;
}
