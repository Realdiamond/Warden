const BASE = (import.meta.env.VITE_API_BASE as string | undefined) ?? "";

export interface CaptureSettings {
  mediaWifiOnly: boolean;
  capturePhotos: boolean;
  captureVoice: boolean;
  captureCalls: boolean;
  captureDocuments: boolean;
  limitMediaSize: boolean;
  maxMediaMb: number;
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

export interface LocationPayload {
  lat: number;
  lon: number;
  accuracyM?: number;
  speedMps?: number;
  battery?: number;
  place?: string; // human-readable area (e.g. "Ikeja, Lagos"), reverse-geocoded on the phone
}

export interface CallPayload {
  number?: string;
  name?: string; // cached contact name from the phone, if the number is in contacts
  direction: string;
  durationSec: number;
  app?: string; // the app an in-app (VoIP) call happened in, e.g. "com.whatsapp"; absent for cellular
}

export interface MessagePayload {
  app: string;
  sender?: string;
  text: string;
  source?: string; // "notification" | "chat"
  direction?: string; // "in" (received) | "out" (sent) — on-screen captures only
  conversation?: string; // chat title (contact/group), for grouping on-screen captures
}

export interface AppUsagePayload {
  packageName: string;
  appLabel?: string;
  foregroundMs: number;
}

export interface StatusPayload {
  permissions?: {
    location?: boolean;
    usage?: boolean;
    notifications?: boolean;
    accessibility?: boolean;
    deviceAdmin?: boolean;
    // Whether the capture services are actually running (Samsung can pause them while the
    // permission still shows granted), and whether the OS lets the app run in the background.
    accessibilityRunning?: boolean;
    notificationsRunning?: boolean;
    batteryUnrestricted?: boolean;
    mediaAccess?: boolean;
    allFilesAccess?: boolean;
    diag?: string[];
    outboxCount?: number;
    outboxOldestAt?: string | null;
  };
  appVersion?: string;
}

export interface EventEnvelope<P = unknown> {
  id: string;
  deviceId: string;
  kind: string;
  capturedAt: string;
  receivedAt: string;
  source?: string;
  payload: P;
}

export interface WatchTerm {
  id: string;
  term: string;
  createdAt: string;
}

export interface WatchMatch {
  id: string;
  capturedAt: string;
  kind: "message" | "call";
  term?: string; // which watch term this match hit (set in the all-terms view)
  source?: string; // "chat" | "notification" — where a message match came from (chat vs alert)
  direction?: string;
  text?: string;
  number?: string;
  name?: string;
  app?: string;
}

export interface WatchGroup {
  key: string;
  title: string;
  app: string;
  kind: string;
  count: number;
  matches: WatchMatch[];
}

export interface Geofence {
  id: string;
  name: string;
  lat: number;
  lon: number;
  radiusM: number;
  createdAt: string;
}

// Payload of a `geofence` event: the phone entered or left a safe zone.
export interface GeofencePayload {
  zoneId: string;
  zoneName: string;
  transition: "enter" | "leave";
  lat: number;
  lon: number;
}

// Payload of a `media` event: a captured file stored in object storage. The bytes are fetched
// separately from /v1/devices/:id/media/:eventId; this is just the metadata.
export interface MediaPayload {
  key: string;
  mediaType: string; // "photo" | "voice" | "call" | "document" | "file"
  contentType: string;
  size: number;
  app?: string;
  name?: string;
  durationSec?: number;
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
  ) {
    super(code);
  }
}

let token: string | null = localStorage.getItem("andsv_token");

export function setToken(t: string | null): void {
  token = t;
  if (t) localStorage.setItem("andsv_token", t);
  else localStorage.removeItem("andsv_token");
}

export function getToken(): string | null {
  return token;
}

async function req<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers: Record<string, string> = {};
  // Only declare a JSON body when one is actually sent — a strict server rejects an empty body
  // carrying a JSON content-type (e.g. the bodyless pair-code / delete requests).
  if (init.body != null) headers["content-type"] = "application/json";
  if (token) headers.authorization = `Bearer ${token}`;
  const res = await fetch(BASE + path, { ...init, headers });
  const body: unknown = res.status === 204 ? null : await res.json().catch(() => null);
  if (!res.ok) {
    const code =
      body && typeof body === "object" && "error" in body ? String((body as { error: unknown }).error) : "request_failed";
    throw new ApiError(res.status, code);
  }
  return body as T;
}

export const api = {
  signup: (email: string, password: string) =>
    req<{ accountId: string; token: string }>("/v1/accounts", {
      method: "POST",
      body: JSON.stringify({ email, password }),
    }),
  login: (email: string, password: string) =>
    req<{ accountId: string; token: string }>("/v1/sessions", {
      method: "POST",
      body: JSON.stringify({ email, password }),
    }),
  listDevices: () => req<{ devices: DeviceSummary[] }>("/v1/devices"),
  createDevice: (name: string) =>
    req<{ deviceId: string; pairCode: string; pairCodeExpiresInMs: number }>("/v1/devices", {
      method: "POST",
      body: JSON.stringify({ name }),
    }),
  getDevice: (id: string) => req<{ device: DeviceSummary }>(`/v1/devices/${id}`),
  relinkDevice: (id: string) =>
    req<{ pairCode: string; pairCodeExpiresInMs: number }>(`/v1/devices/${id}/pair-code`, {
      method: "POST",
    }),
  deleteDevice: (id: string) => req<{ deleted: boolean }>(`/v1/devices/${id}`, { method: "DELETE" }),
  setRules: (id: string, blockedApps: string[]) =>
    req<{ blockedApps: string[] }>(`/v1/devices/${id}/rules`, {
      method: "PUT",
      body: JSON.stringify({ blockedApps }),
    }),
  setCaptureSettings: (id: string, captureSettings: CaptureSettings) =>
    req<{ captureSettings: CaptureSettings }>(`/v1/devices/${id}/rules`, {
      method: "PUT",
      body: JSON.stringify({ captureSettings }),
    }),
  sendCommand: (id: string, type: "lock" | "unlock") =>
    req<{ id: string; type: string }>(`/v1/devices/${id}/commands`, {
      method: "POST",
      body: JSON.stringify({ type }),
    }),
  getEvents: (
    id: string,
    kind?: string,
    limit = 100,
    opts: { source?: string; before?: string | null; beforeId?: string | null } = {},
  ) =>
    req<{ events: EventEnvelope[]; nextBefore: string | null; nextBeforeId: string | null }>(
      `/v1/devices/${id}/events?${new URLSearchParams({
        ...(kind ? { kind } : {}),
        ...(opts.source ? { source: opts.source } : {}),
        ...(opts.before ? { before: opts.before } : {}),
        ...(opts.beforeId ? { beforeId: opts.beforeId } : {}),
        limit: String(limit),
      })}`,
    ),
  // Incremental sync: only events received after the browser cache cursor.
  syncDevice: (id: string, after?: string | null, afterId?: string | null, checkpoint = false) =>
    req<{ device: DeviceSummary; events: EventEnvelope[]; nextAfter: string | null; nextAfterId: string | null }>(
      `/v1/devices/${id}/sync?${new URLSearchParams({
        ...(checkpoint ? { checkpoint: "1" } : {}),
        ...(after ? { after } : {}),
        ...(afterId ? { afterId } : {}),
        limit: "500",
      })}`,
    ),
  // One-time self-repair: tag historical message rows so chats/alerts split for old data too.
  backfill: () =>
    req<{ processed: number; remaining: number }>(`/v1/maint/backfill`, { method: "POST" }),
  listWatchTerms: (id: string) => req<{ terms: WatchTerm[] }>(`/v1/devices/${id}/watch-terms`),
  addWatchTerm: (id: string, term: string) =>
    req<{ term: WatchTerm }>(`/v1/devices/${id}/watch-terms`, {
      method: "POST",
      body: JSON.stringify({ term }),
    }),
  deleteWatchTerm: (id: string, termId: string) =>
    req<{ deleted: boolean }>(`/v1/devices/${id}/watch-terms/${termId}`, { method: "DELETE" }),
  // With a term, matches that one term; without, matches across every watch term on the device
  // (the "all terms" view — used for the browse list and the today-count badge).
  getWatchMatches: (id: string, term?: string) =>
    req<{ term: string; totalMatches: number; groups: WatchGroup[] }>(
      `/v1/devices/${id}/watch-matches${term ? `?${new URLSearchParams({ term })}` : ""}`,
    ),
  listGeofences: (id: string) => req<{ zones: Geofence[] }>(`/v1/devices/${id}/geofences`),
  createGeofence: (id: string, z: { name: string; lat: number; lon: number; radiusM: number }) =>
    req<{ zone: Geofence }>(`/v1/devices/${id}/geofences`, { method: "POST", body: JSON.stringify(z) }),
  deleteGeofence: (id: string, zoneId: string) =>
    req<{ deleted: boolean }>(`/v1/devices/${id}/geofences/${zoneId}`, { method: "DELETE" }),
};
