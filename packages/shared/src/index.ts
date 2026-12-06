// Shared contracts for Andsv. Owned here, used by every part — change rules here, not in the
// apps.

/**
 * Every signal a monitored phone reports is an "event" of one kind.
 */
export type EventKind =
  | "location" // where the phone is
  | "app_usage" // which app is in the foreground, for how long
  | "message" // message contents observed in a messaging app
  | "call" // call started/ended, number, direction, (optionally) audio ref
  | "screen" // a live-screen session marker
  | "control" // a remote-control session marker
  | "status" // heartbeat / battery / app-health
  | "geofence" // entered/left a safe zone (derived from locations, server-side)
  | "media"; // a captured file (photo, voice note, call recording) stored in object storage

export const EVENT_KINDS: readonly EventKind[] = [
  "location",
  "app_usage",
  "message",
  "call",
  "screen",
  "control",
  "status",
  "geofence",
  "media",
] as const;

export function isEventKind(value: string): value is EventKind {
  return (EVENT_KINDS as readonly string[]).includes(value);
}

/**
 * Sensitive kinds carry private content (what was said, exactly where someone is). Their payloads
 * are encrypted at rest and never returned in bulk list endpoints without an explicit reveal.
 */
const SENSITIVE_KINDS: ReadonlySet<EventKind> = new Set<EventKind>([
  "location",
  "message",
  "call",
  "geofence",
  "media",
]);

export function isSensitiveKind(kind: EventKind): boolean {
  return SENSITIVE_KINDS.has(kind);
}

// ---- Payload shapes -------------------------------------------------------

export interface LocationPayload {
  lat: number;
  lon: number;
  accuracyM?: number; // horizontal accuracy in metres
  speedMps?: number;
  battery?: number; // 0..1
}

export interface AppUsagePayload {
  packageName: string;
  appLabel?: string;
  foregroundMs: number;
  startedAt: string; // ISO
}

// Reported payloads are validated against these shapes at the edge (see services/api).

// ---- Pairing & consent ----------------------------------------------------

/**
 * What the monitored app must send to pair. `consentAcceptedAt` is required: the device is not
 * activated, and no events are accepted, until it is recorded.
 */
export interface PairRequest {
  pairCode: string;
  deviceName: string;
  platform: "android";
  appVersion: string;
  consentAcceptedAt: string; // ISO timestamp of the on-device agreement
}

export interface PairResponse {
  deviceId: string;
  deviceToken: string; // long-lived bearer the monitored app sends with every event
}

// ---- API DTOs -------------------------------------------------------------

// The largest file the system will ever store, whatever the parent sets. Covers all realistic
// WhatsApp media (photos/videos cap at 16 MB) and call recordings.
export const MEDIA_HARD_CAP_MB = 100;

export interface CaptureSettings {
  mediaWifiOnly: boolean; // only upload media on wifi (protects the phone's data plan)
  capturePhotos: boolean; // WhatsApp photos
  captureVoice: boolean; // WhatsApp voice notes
  captureCalls: boolean; // call recordings (direct on <=8.1, harvested on 9+)
  captureDocuments: boolean; // WhatsApp documents (PDFs, Word, etc.)
  limitMediaSize: boolean; // apply the maxMediaMb cap; off = any size (up to the hard cap)
  maxMediaMb: number; // skip files larger than this when limitMediaSize is on
}

export const DEFAULT_CAPTURE_SETTINGS: CaptureSettings = {
  mediaWifiOnly: true,
  capturePhotos: true,
  captureVoice: true,
  captureCalls: true,
  captureDocuments: true,
  limitMediaSize: true,
  maxMediaMb: 20,
};

/**
 * Parse capture settings JSON, filling any missing or invalid field from `base`
 * (the defaults, or the currently stored settings when applying a partial update,
 * so omitted fields keep their current values instead of resetting to defaults).
 */
export function parseCaptureSettings(
  raw: string | null | undefined,
  base: CaptureSettings = DEFAULT_CAPTURE_SETTINGS,
): CaptureSettings {
  if (!raw) return { ...base };
  try {
    const v = JSON.parse(raw) as Partial<CaptureSettings>;
    const d = base;
    return {
      mediaWifiOnly: typeof v.mediaWifiOnly === "boolean" ? v.mediaWifiOnly : d.mediaWifiOnly,
      capturePhotos: typeof v.capturePhotos === "boolean" ? v.capturePhotos : d.capturePhotos,
      captureVoice: typeof v.captureVoice === "boolean" ? v.captureVoice : d.captureVoice,
      captureCalls: typeof v.captureCalls === "boolean" ? v.captureCalls : d.captureCalls,
      captureDocuments: typeof v.captureDocuments === "boolean" ? v.captureDocuments : d.captureDocuments,
      limitMediaSize: typeof v.limitMediaSize === "boolean" ? v.limitMediaSize : d.limitMediaSize,
      maxMediaMb:
        typeof v.maxMediaMb === "number" && v.maxMediaMb >= 1 && v.maxMediaMb <= MEDIA_HARD_CAP_MB
          ? Math.round(v.maxMediaMb)
          : d.maxMediaMb,
    };
  } catch {
    return { ...base };
  }
}

export interface DeviceSummary {
  id: string;
  name: string | null;
  platform: string | null;
  pairedAt: string | null;
  consentAcceptedAt: string | null;
  lastSeenAt: string | null;
  blockedApps?: string[];
  captureSettings?: CaptureSettings;
}

export interface EventEnvelope<P = unknown> {
  id: string;
  deviceId: string;
  kind: EventKind;
  capturedAt: string; // ISO, when it happened on the phone
  receivedAt: string; // ISO, when the server stored it
  payload: P;
}

export const PAIR_CODE_TTL_MS = 15 * 60 * 1000; // a pair code is valid for 15 minutes
