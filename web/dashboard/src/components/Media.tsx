import { Fragment, useEffect, useMemo, useRef, useState } from "react";
import { Image as ImageIcon, Mic, Phone, Play, Download } from "lucide-react";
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
  const [day, setDay] = useState<string>(() => new Date().toDateString());

  const dayOptions = useMemo(() => {
    const set = new Set<string>();
    set.add(new Date().toDateString());
    for (const m of items) set.add(new Date(m.capturedAt).toDateString());
    return Array.from(set).sort((a, b) => new Date(b).getTime() - new Date(a).getTime());
  }, [items]);

  const shown = useMemo(
    () => (day === "all" ? items : items.filter((m) => new Date(m.capturedAt).toDateString() === day)),
    [items, day],
  );
  const photos = shown.filter((m) => isImage(m.payload));
  const audios = shown.filter((m) => !isImage(m.payload));
  // Calls are happening but no recording has ever arrived — the phone's call recorder is probably
  // off or unsupported. Surfaced so the parent isn't left guessing.
  const hasAnyRecording = items.some((m) => m.payload.mediaType === "call");
  const recordingsMissing = callCount > 0 && !hasAnyRecording;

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

      <p className="muted" style={{ marginBottom: "0.9rem" }}>
        Photos, voice notes and call recordings captured from the phone. Files upload over wifi to
        keep the phone's data plan low.
      </p>

      {recordingsMissing && (
        <div className="media-warn" data-testid="recordings-warn">
          <strong>No call recordings yet</strong> — {callCount} call{callCount === 1 ? "" : "s"} logged but
          nothing recorded. Turn on call recording in the phone's own dialer settings (Phone app →
          Settings → Record calls). Some phones (e.g. Pixel) and regions don't support it.
        </div>
      )}

      {shown.length === 0 ? (
        <p className="panel-empty">
          {day === "all" ? "No media captured yet." : `Nothing captured ${dayLabel(day).toLowerCase()}.`}
        </p>
      ) : (
        <>
          {photos.length > 0 && (
            <div className="media-grid" data-testid="media-photos">
              {photos.map((m) => (
                <PhotoTile key={m.id} deviceId={deviceId} id={m.id} payload={m.payload} />
              ))}
            </div>
          )}
          {audios.length > 0 && (
            <ul className="row-list" data-testid="media-audio" style={{ marginTop: photos.length ? "1rem" : 0 }}>
              {audios.map((m) => (
                <Fragment key={m.id}>
                  <AudioRow deviceId={deviceId} id={m.id} payload={m.payload} capturedAt={m.capturedAt} />
                </Fragment>
              ))}
            </ul>
          )}
        </>
      )}
    </section>
  );
}
