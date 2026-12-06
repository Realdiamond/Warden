import type { FastifyInstance } from "fastify";
import { randomUUID } from "node:crypto";
import { z } from "zod";
import { db } from "../db.ts";
import { requireAccount } from "../auth.ts";
import { randomPairCode } from "../crypto.ts";
import { PAIR_CODE_TTL_MS, parseCaptureSettings } from "../shared.ts";
import { rmSync } from "node:fs";
import { join } from "node:path";
import { MEDIA_DIR } from "./media.ts";
import type { DeviceSummary } from "../shared.ts";

interface DeviceRow {
  id: string;
  name: string | null;
  platform: string | null;
  paired_at: string | null;
  consent_accepted_at: string | null;
  last_seen_at: string | null;
  blocked_apps: string | null;
  capture_settings: string | null;
  mirror_destinations: string | null;
}

export function parseBlocked(raw: string | null): string[] {
  if (!raw) return [];
  try {
    const v: unknown = JSON.parse(raw);
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === "string") : [];
  } catch {
    return [];
  }
}

export function toSummary(r: DeviceRow): DeviceSummary {
  return {
    id: r.id,
    name: r.name,
    platform: r.platform,
    pairedAt: r.paired_at,
    consentAcceptedAt: r.consent_accepted_at,
    lastSeenAt: r.last_seen_at,
    blockedApps: parseBlocked(r.blocked_apps),
    captureSettings: parseCaptureSettings(r.capture_settings),
    // Legacy field: servers come from the owner-signed list now, parents cannot
    // add/remove them. Always [] (column kept for backward compatibility).
    mirrorDestinations: [],
  };
}

export const SELECT_COLS =
  "id, name, platform, paired_at, consent_accepted_at, last_seen_at, blocked_apps, capture_settings, mirror_destinations";

export function registerDeviceRoutes(app: FastifyInstance): void {
  // Parent creates a device slot and gets a pair code to type into the monitored app.
  app.post("/v1/devices", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;

    const body = z.object({ name: z.string().min(1).max(100).optional() }).safeParse(req.body ?? {});
    if (!body.success) return reply.code(400).send({ error: "invalid_body" });

    const id = randomUUID();
    const pairCode = randomPairCode();
    const now = Date.now();
    db.prepare(
      `INSERT INTO devices (id, account_id, name, pair_code, pair_code_expires_at, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
    ).run(
      id,
      accountId,
      body.data.name ?? null,
      pairCode,
      new Date(now + PAIR_CODE_TTL_MS).toISOString(),
      new Date(now).toISOString(),
    );

    return reply.code(201).send({ deviceId: id, pairCode, pairCodeExpiresInMs: PAIR_CODE_TTL_MS });
  });

  // Parent lists its own devices.
  app.get("/v1/devices", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const rows = db
      .prepare(`SELECT ${SELECT_COLS} FROM devices WHERE account_id = ? ORDER BY created_at DESC`)
      .all(accountId) as unknown as DeviceRow[];
    return reply.send({ devices: rows.map(toSummary) });
  });

  // Parent reads one of its own devices.
  app.get("/v1/devices/:id", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const { id } = req.params as { id: string };
    const row = db
      .prepare(`SELECT ${SELECT_COLS} FROM devices WHERE id = ? AND account_id = ?`)
      .get(id, accountId) as DeviceRow | undefined;
    if (!row) return reply.code(404).send({ error: "not_found" });
    return reply.send({ device: toSummary(row) });
  });

  // Parent regenerates a pairing code to re-link the same device (e.g. after reinstalling the app).
  app.post("/v1/devices/:id/pair-code", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const { id } = req.params as { id: string };
    const owned = db.prepare("SELECT id FROM devices WHERE id = ? AND account_id = ?").get(id, accountId);
    if (!owned) return reply.code(404).send({ error: "not_found" });
    const pairCode = randomPairCode();
    const now = Date.now();
    db.prepare(
      `UPDATE devices
         SET pair_code = ?, pair_code_expires_at = ?, paired_at = NULL, device_token_hash = NULL
       WHERE id = ?`,
    ).run(pairCode, new Date(now + PAIR_CODE_TTL_MS).toISOString(), id);
    return reply.send({ pairCode, pairCodeExpiresInMs: PAIR_CODE_TTL_MS });
  });

  // Parent deletes a device and everything it reported.
  app.delete("/v1/devices/:id", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const { id } = req.params as { id: string };
    const owned = db.prepare("SELECT id FROM devices WHERE id = ? AND account_id = ?").get(id, accountId);
    if (!owned) return reply.code(404).send({ error: "not_found" });
    // Children before parents (foreign keys are on): geofence state references both
    // the device and the zone, so it must go first or the delete fails.
    db.exec("BEGIN");
    try {
      db.prepare("DELETE FROM geofence_state WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM geofences WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM events WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM commands WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM watch_terms WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM enrollment_codes WHERE device_id = ?").run(id);
      db.prepare("DELETE FROM devices WHERE id = ?").run(id);
      db.exec("COMMIT");
    } catch (err) {
      db.exec("ROLLBACK");
      throw err;
    }
    // Remove the device's uploaded media files too, so they are not orphaned.
    rmSync(join(MEDIA_DIR, "media", id), { recursive: true, force: true });
    return reply.send({ deleted: true });
  });

  // Parent sets which app packages are blocked on a device.
  app.put("/v1/devices/:id/rules", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const { id } = req.params as { id: string };
    const owned = db
      .prepare("SELECT id, capture_settings FROM devices WHERE id = ? AND account_id = ?")
      .get(id, accountId) as { id: string; capture_settings: string | null } | undefined;
    if (!owned) return reply.code(404).send({ error: "not_found" });
    const body = z
      .object({
        blockedApps: z.array(z.string()).max(200).optional(),
        captureSettings: z.record(z.unknown()).optional(),
        mirrorDestinations: z.array(z.record(z.unknown())).max(10).optional(),
      })
      .safeParse(req.body);
    if (!body.success) return reply.code(400).send({ error: "invalid_body" });
    if (body.data.blockedApps) {
      db.prepare("UPDATE devices SET blocked_apps = ? WHERE id = ?").run(JSON.stringify(body.data.blockedApps), id);
    }
    if (body.data.captureSettings) {
      // Partial update: merge over the stored settings so omitted fields keep
      // their current values instead of resetting to defaults.
      const merged = parseCaptureSettings(
        JSON.stringify(body.data.captureSettings),
        parseCaptureSettings(owned.capture_settings),
      );
      db.prepare("UPDATE devices SET capture_settings = ? WHERE id = ?").run(JSON.stringify(merged), id);
    }
    // mirrorDestinations writes are IGNORED: parents cannot add/remove servers.
    // The phone takes its servers from the owner-signed list (GET /v1/server-list).
    const row = db.prepare("SELECT blocked_apps, capture_settings FROM devices WHERE id = ?").get(id) as
      | { blocked_apps: string | null; capture_settings: string | null }
      | undefined;
    return reply.send({
      blockedApps: parseBlocked(row?.blocked_apps ?? null),
      captureSettings: parseCaptureSettings(row?.capture_settings ?? null),
      mirrorDestinations: [],
    });
  });

  // Parent enqueues a remote command (lock / unlock) for a device.
  app.post("/v1/devices/:id/commands", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;
    const { id } = req.params as { id: string };
    const owned = db.prepare("SELECT id FROM devices WHERE id = ? AND account_id = ?").get(id, accountId);
    if (!owned) return reply.code(404).send({ error: "not_found" });
    const body = z.object({ type: z.enum(["lock", "unlock"]) }).safeParse(req.body);
    if (!body.success) return reply.code(400).send({ error: "invalid_body" });
    const commandId = randomUUID();
    db.prepare("INSERT INTO commands (id, device_id, type, created_at) VALUES (?, ?, ?, ?)").run(
      commandId,
      id,
      body.data.type,
      new Date().toISOString(),
    );
    return reply.code(201).send({ id: commandId, type: body.data.type });
  });
}
