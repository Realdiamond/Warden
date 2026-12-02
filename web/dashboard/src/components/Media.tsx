import { Fragment, useEffect, useMemo, useRef, useState } from "react";
import { Image as ImageIcon, Mic, Phone, Play, Download, FileText } from "lucide-react";
import { getToken, type EventEnvelope, type MediaPayload } from "../api";
import { appName, dayLabel, shortTime, pluralize } from "../lib/format";

function apiBase(): string {
  return (import.meta.env.VITE_API_BASE as string | undefined) || window.location.origin;
}

/** Fetch a media file (with auth) and hand back a blob URL, revoking it on cleanup. */
function useMediaBlob(deviceId: string, id: string, enabled: boolean): string | null {
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    if (!enabled) return;
    let live = true;
    let made: string | null = null;
    (async () => {
      try {
        const r = await fetch(`${apiBase()}/v1/devices/${deviceId}/media/${id}`, {
          headers: { authorization: `Bearer ${getToken() ?? ""}` },
        });
        if (!r.ok) return;
        const blob = await r.blob();
        if (!live) return;
        made = URL.createObjectURL(blob);
        setUrl(made);
      } catch {
        /* leave null */
      }
    })();
    return () => {
      live = false;
      if (made) URL.revokeObjectURL(made);
    };
  }, [deviceId, id, enabled]);
  return url;
}

function isImage(p: MediaPayload): boolean {
  return p.mediaType === "photo" || p.contentType.startsWith("image/");
}

function PhotoTile({ deviceId, id, payload }: { deviceId: string; id: string; payload: MediaPayload }) {
  const url = useMediaBlob(deviceId, id, true);
  return (
    <a className="media-tile" href={url ?? undefined} target="_blank" rel="noreferrer" title={payload.app ? appName(payload.app) : "Photo"}>
      {url ? <img src={url} alt="Captured media" loading="lazy" /> : <div className="media-skel" />}
    </a>
  );
}

function AudioRow({
  deviceId,
  id,
  payload,
  capturedAt,
}: {
  deviceId: string;
  id: string;
  payload: MediaPayload;
  capturedAt: string;
}) {
  const [load, setLoad] = useState(false);
  const url = useMediaBlob(deviceId, id, load);
  const audioRef = useRef<HTMLAudioElement>(null);
  useEffect(() => {
    if (url && audioRef.current) audioRef.current.play().catch(() => {});
  }, [url]);
  const isCall = payload.mediaType === "call";
  const title =
    payload.name ?? (isCall ? "Call recording" : payload.mediaType === "voice" ? "Voice note" : "Audio");
  return (
    <li className="row-item media-audio">
      <span className="row-icon">{isCall ? <Phone size={16} /> : <Mic size={16} />}</span>
      <div className="row-main">
        <span className="row-title">{title}</span>
        <span className="row-sub">
          {isCall ? "Call recording" : payload.mediaType === "voice" ? "Voice note" : "Audio"}
          {payload.app ? ` · ${appName(payload.app)}` : ""}
          {payload.durationSec ? ` · ${payload.durationSec}s` : ""}
        </span>
      </div>
      {url ? (
        <audio ref={audioRef} className="media-player" controls src={url} preload="none" />
      ) : (
        <button className="secondary media-play" onClick={() => setLoad(true)} disabled={load}>
          <Play size={14} /> {load ? "Loading…" : "Play"}
        </button>
      )}
      <a
        className="media-dl"
        href={url ?? undefined}
        download
        aria-label="Download"
        onClick={(e) => {
          if (!url) {
            e.preventDefault();
            setLoad(true);
          }
        }}
      >
        <Download size={15} />
      </a>
      <span className="row-time">{shortTime(capturedAt)}</span>
    </li>
  );
}

function DocumentRow({
  deviceId,
  id,
  payload,
  capturedAt,
}: {
  deviceId: string;
  id: string;
  payload: MediaPayload;
  capturedAt: string;
}) {
  const [load, setLoad] = useState(false);
  const url = useMediaBlob(deviceId, id, load);
  const name = payload.name ?? "Document";
  return (
    <li className="row-item media-audio">
      <span className="row-icon"><FileText size={16} /></span>
      <div className="row-main">
        <span className="row-title">{name}</span>
        <span className="row-sub">
          {payload.contentType.split("/").pop()?.toUpperCase() ?? "File"}
          {payload.app ? ` · ${appName(payload.app)}` : ""}
          {payload.size ? ` · ${(payload.size / 1024).toFixed(0)} KB` : ""}
        </span>
      </div>
      <a
        className="media-dl"
        href={url ?? undefined}
        download={name}
        aria-label="Download"
        onClick={(e) => {
          if (!url) {
            e.preventDefault();
            setLoad(true);
          }
        }}
      >
        <Download size={15} /> {load && !url ? "Loading…" : "Download"}
      </a>
      <span className="row-time">{shortTime(capturedAt)}</span>
    </li>
  );
}

export function Media({
  deviceId,
  items,
  callCount = 0,
}: {
  deviceId: string;
  items: EventEnvelope<MediaPayload>[];
  // How many calls have been logged — used to warn when recordings aren't coming through.
  callCount?: number;
}) {
  // Self-contained day filter, defaulting to today (consistent with Chats / Watchlist).
  // Sub-tab: photos / voice notes / call recordings, so one page isn't crowded.
  const [sub, setSub] = useState<"photos" | "voice" | "call" | "docs">("photos");
  const [day, setDay] = useState<string>(() => new Date().toDateString());

  // Split everything up front, so each sub-tab shows a count.
  const byKind = useMemo(() => {
    const photos: EventEnvelope<MediaPayload>[] = [];
    const voice: EventEnvelope<MediaPayload>[] = [];
    const call: EventEnvelope<MediaPayload>[] = [];
    const docs: EventEnvelope<MediaPayload>[] = [];
    for (const m of items) {
      if (isImage(m.payload)) photos.push(m);
      else if (m.payload.mediaType === "call") call.push(m);
      else if (m.payload.mediaType === "document") docs.push(m);
      else voice.push(m);
    }
    return { photos, voice, call, docs };
  }, [items]);

  const current = byKind[sub];

  const dayOptions = useMemo(() => {
    const set = new Set<string>();
    set.add(new Date().toDateString());
    for (const m of current) set.add(new Date(m.capturedAt).toDateString());
    return Array.from(set).sort((a, b) => new Date(b).getTime() - new Date(a).getTime());
  }, [current]);

  const shown = useMemo(
    () => (day === "all" ? current : current.filter((m) => new Date(m.capturedAt).toDateString() === day)),
    [current, day],
  );

  // Calls are happening but no recording has ever arrived — the phone's recorder is probably off.
  const recordingsMissing = callCount > 0 && byKind.call.length === 0;

  const SUBS = [
    { id: "photos" as const, label: "Photos", icon: <ImageIcon size={15} />, n: byKind.photos.length },
    { id: "voice" as const, label: "Voice notes", icon: <Mic size={15} />, n: byKind.voice.length },
    { id: "call" as const, label: "Call recordings", icon: <Phone size={15} />, n: byKind.call.length },
    { id: "docs" as const, label: "Documents", icon: <FileText size={15} />, n: byKind.docs.length },
  ];

  return (
    <section className="panel" data-testid="media">
      <div className="panel-head">
        <ImageIcon size={18} />
        <h2>Media</h2>
        {items.length > 0 && <span className="panel-head-meta">{pluralize(items.length, "item")}</span>}
        <label className="day-select">
          <span className="day-select-label">Day</span>
          <select value={day} onChange={(e) => setDay(e.target.value)} aria-label="Filter by day">
            <option value="all">All days</option>
            {dayOptions.map((d) => (
              <option key={d} value={d}>
                {dayLabel(d)}
              </option>
            ))}
          </select>
        </label>
      </div>

      <div className="media-subtabs" data-testid="media-subtabs" role="tablist">
        {SUBS.map((s) => (
          <button
            key={s.id}
            role="tab"
            aria-selected={sub === s.id}
            className={`media-subtab ${sub === s.id ? "active" : ""}`}
            onClick={() => {
              setSub(s.id);
              setDay((d) => d); // keep day
            }}
          >
            {s.icon}
            <span>{s.label}</span>
            {s.n > 0 && <span className="media-subcount">{s.n}</span>}
          </button>
        ))}
      </div>

      {sub === "call" && recordingsMissing && (
        <div className="media-warn" data-testid="recordings-warn">
          <strong>No call recordings yet</strong> — {callCount} call{callCount === 1 ? "" : "s"} logged but
          nothing recorded. Turn on call recording in the phone's own dialer settings (Phone app →
          Settings → Record calls). Some phones (e.g. Pixel) and regions don't support it.
        </div>
      )}

      {shown.length === 0 ? (
        <p className="panel-empty">
          {sub === "photos"
            ? "No photos captured yet."
            : sub === "voice"
              ? "No voice notes captured yet."
              : sub === "docs"
                ? "No documents captured yet."
                : "No call recordings yet."}
        </p>
      ) : sub === "photos" ? (
        <div className="media-grid" data-testid="media-photos">
          {shown.map((m) => (
            <PhotoTile key={m.id} deviceId={deviceId} id={m.id} payload={m.payload} />
          ))}
        </div>
      ) : sub === "docs" ? (
        <ul className="row-list" data-testid="media-docs">
          {shown.map((m) => (
            <Fragment key={m.id}>
              <DocumentRow deviceId={deviceId} id={m.id} payload={m.payload} capturedAt={m.capturedAt} />
            </Fragment>
          ))}
        </ul>
      ) : (
        <ul className="row-list" data-testid="media-audio">
          {shown.map((m) => (
            <Fragment key={m.id}>
              <AudioRow deviceId={deviceId} id={m.id} payload={m.payload} capturedAt={m.capturedAt} />
            </Fragment>
          ))}
        </ul>
      )}
    </section>
  );
}
