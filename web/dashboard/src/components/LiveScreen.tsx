import { useEffect, useRef, useState, type PointerEvent } from "react";
import {
  MonitorPlay,
  Square,
  MousePointerClick,
  ArrowLeft,
  Home,
  SquareStack,
  SendHorizontal,
} from "lucide-react";
import { getToken } from "../api.ts";

function wsBase(): string {
  const base = (import.meta.env.VITE_API_BASE as string | undefined) || window.location.origin;
  return base.replace(/^http/, "ws");
}

/**
 * Live screen viewer: streams JPEG frames from the phone and, with Control on, sends back full
 * remote input — tap, swipe/scroll, long-press, Back/Home/Recents and typed text.
 */
export function LiveScreen({ deviceId }: { deviceId: string }) {
  const [active, setActive] = useState(false);
  const [status, setStatus] = useState("");
  const [control, setControl] = useState(false);
  const [text, setText] = useState("");
  const wsRef = useRef<WebSocket | null>(null);
  const imgRef = useRef<HTMLImageElement>(null);
  const metaRef = useRef<{ w: number; h: number } | null>(null);
  const downRef = useRef<{ x: number; y: number; t: number } | null>(null);
  const longTimer = useRef<number | null>(null);
  const handledRef = useRef(false);

  function send(msg: Record<string, unknown>) {
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(msg));
  }

  // Map a screen pixel on the <img> to the phone's own screen coordinates.
  function toScreen(clientX: number, clientY: number): { x: number; y: number } | null {
    const meta = metaRef.current;
    const img = imgRef.current;
    if (!meta || !img) return null;
    const rect = img.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return null;
    return {
      x: Math.round(((clientX - rect.left) / rect.width) * meta.w),
      y: Math.round(((clientY - rect.top) / rect.height) * meta.h),
    };
  }

  function clearLong() {
    if (longTimer.current) {
      window.clearTimeout(longTimer.current);
      longTimer.current = null;
    }
  }

  function onPointerDown(e: PointerEvent<HTMLImageElement>) {
    if (!control) return;
    e.preventDefault();
    const p = toScreen(e.clientX, e.clientY);
    if (!p) return;
    downRef.current = { ...p, t: Date.now() };
    handledRef.current = false;
    clearLong();
    longTimer.current = window.setTimeout(() => {
      const d = downRef.current;
      if (d) {
        send({ type: "longpress", x: d.x, y: d.y });
        handledRef.current = true;
      }
    }, 550);
  }

  function onPointerUp(e: PointerEvent<HTMLImageElement>) {
    if (!control) return;
    clearLong();
    const down = downRef.current;
    downRef.current = null;
    if (!down || handledRef.current) return;
    const p = toScreen(e.clientX, e.clientY);
    if (!p) return;
    const dist = Math.hypot(p.x - down.x, p.y - down.y);
    const dt = Date.now() - down.t;
    if (dist < 14) {
      send({ type: "tap", x: down.x, y: down.y });
    } else {
      // A drag becomes a swipe / scroll on the phone.
      send({ type: "swipe", x1: down.x, y1: down.y, x2: p.x, y2: p.y, ms: Math.min(900, Math.max(80, dt)) });
    }
  }

  function onPointerCancel() {
    clearLong();
    downRef.current = null;
  }

  // Tell the phone whether we're actively controlling, so it raises the frame rate (smoother taps
  // and scrolling) while Control is on and drops back to the low idle rate when it's off.
  useEffect(() => {
    if (active) send({ type: "control", on: control });
  }, [control, active]);

  function sendText() {
    const t = text;
    if (!t) return;
    send({ type: "text", text: t });
    setText("");
  }

  function start() {
    const token = getToken();
    if (!token) return;
    const ws = new WebSocket(`${wsBase()}/v1/stream/viewer?deviceId=${deviceId}&token=${token}`);
    ws.binaryType = "arraybuffer";
    setStatus("Connecting…");
    ws.onopen = () => setStatus("Connected — waiting for the phone to share…");
    ws.onmessage = (e) => {
      if (typeof e.data === "string") {
        try {
          const m = JSON.parse(e.data);
          if (m.type === "meta") metaRef.current = { w: m.w, h: m.h };
          if (m.type === "status") setStatus(m.text ?? "");
        } catch {
          /* ignore */
        }
        return;
      }
      const url = URL.createObjectURL(new Blob([e.data as ArrayBuffer], { type: "image/jpeg" }));
      const img = imgRef.current;
      if (img) {
        const prev = img.src;
        img.src = url;
        if (prev.startsWith("blob:")) URL.revokeObjectURL(prev);
      }
      setStatus("");
    };
    ws.onclose = () => {
      setActive(false);
      setStatus("Disconnected");
    };
    ws.onerror = () => setStatus("Connection error");
    wsRef.current = ws;
    setActive(true);
  }

  function stop() {
    // Tell the phone to stop sharing immediately (no grace delay), then close.
    send({ type: "stopshare" });
    wsRef.current?.close();
    wsRef.current = null;
    setActive(false);
    setStatus("");
  }

  useEffect(() => () => wsRef.current?.close(), []);

  return (
    <div>
      <div className="live-controls">
        {!active ? (
          <button className="secondary" onClick={start}>
            <MonitorPlay size={15} />
            View screen
          </button>
        ) : (
          <button className="danger-btn" onClick={stop}>
            <Square size={14} />
            Stop
          </button>
        )}
        {active && (
          <label className={`switch ${control ? "active" : ""}`}>
            <MousePointerClick size={14} />
            Control
            <input type="checkbox" checked={control} onChange={(e) => setControl(e.target.checked)} />
            <span className="switch-track" />
          </label>
        )}
        {status && <span className="muted">{status}</span>}
      </div>

      {active && (
        <div className="live-frame">
          <img
            ref={imgRef}
            className={`live-img ${control ? "live-control" : ""}`}
            alt="Live screen"
            onPointerDown={onPointerDown}
            onPointerUp={onPointerUp}
            onPointerCancel={onPointerCancel}
            onPointerLeave={onPointerCancel}
            style={{ touchAction: control ? "none" : "auto" }}
            data-testid="live-img"
          />
        </div>
      )}

      {active && control && (
        <div className="live-remote">
          <div className="live-keys">
            <button className="secondary" onClick={() => send({ type: "key", key: "back" })}>
              <ArrowLeft size={15} /> Back
            </button>
            <button className="secondary" onClick={() => send({ type: "key", key: "home" })}>
              <Home size={15} /> Home
            </button>
            <button className="secondary" onClick={() => send({ type: "key", key: "recents" })}>
              <SquareStack size={15} /> Recents
            </button>
          </div>
          <div className="live-type">
            <input
              value={text}
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") sendText();
              }}
              placeholder="Type into the field that's focused on the phone…"
              aria-label="Type text on the phone"
            />
            <button className="primary" onClick={sendText}>
              <SendHorizontal size={15} /> Send
            </button>
          </div>
          <p className="muted live-hint">Tap to tap · drag to swipe/scroll · hold for long-press.</p>
        </div>
      )}
    </div>
  );
}
