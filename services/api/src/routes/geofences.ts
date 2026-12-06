import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify";
import { randomUUID } from "node:crypto";
import { z } from "zod";
import { db } from "../db.ts";
import { requireAccount } from "../auth.ts";

interface ZoneRow {
  id: string;
  name: string;
  lat: number;
  lon: number;
  radius_m: number;
  created_at: string;
}

export function registerGeofenceRoutes(app: FastifyInstance): void {
  async function ownDevice(req: FastifyRequest, reply: FastifyReply, id: string) {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return null;
    const owned = db.prepare("SELECT id FROM devices WHERE id = ? AND account_id = ?").get(id, accountId);
    if (!owned) {
      reply.code(404).send({ error: "not_found" });
      return null;
    }
    return accountId;
  }

  // List the device's safe zones.
  app.get("/v1/devices/:id/geofences", async (req, reply) => {
    const { id } = req.params as { id: string };
    if (!(await ownDevice(req, reply, id))) return;
    const rows = db
      .prepare("SELECT id, name, lat, lon, radius_m, created_at FROM geofences WHERE device_id = ? ORDER BY created_at DESC")
      .all(id) as unknown as ZoneRow[];
    return reply.send({
      zones: rows.map((r) => ({ id: r.id, name: r.name, lat: r.lat, lon: r.lon, radiusM: r.radius_m, createdAt: r.created_at })),
    });
  });

  // Create a safe zone (centre + radius).
  app.post("/v1/devices/:id/geofences", async (req, reply) => {
    const { id } = req.params as { id: string };
    if (!(await ownDevice(req, reply, id))) return;
    const parsed = z
      .object({
        name: z.string().trim().min(1).max(60),
        lat: z.number().min(-90).max(90),
        lon: z.number().min(-180).max(180),
        radiusM: z.number().min(20).max(20_000),
      })
      .safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: "invalid_body" });
    const { name, lat, lon, radiusM } = parsed.data;
    const zoneId = randomUUID();
    const now = new Date().toISOString();
    db.prepare("INSERT INTO geofences (id, device_id, name, lat, lon, radius_m, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)").run(
      zoneId,
      id,
      name,
      lat,
      lon,
      radiusM,
      now,
    );
    return reply.code(201).send({ zone: { id: zoneId, name, lat, lon, radiusM, createdAt: now } });
  });

  // Delete a safe zone and its tracked state.
  app.delete("/v1/devices/:id/geofences/:zoneId", async (req, reply) => {
    const { id, zoneId } = req.params as { id: string; zoneId: string };
    if (!(await ownDevice(req, reply, id))) return;
    // State references the zone, so delete it first or the zone delete fails on the FK.
    db.prepare("DELETE FROM geofence_state WHERE zone_id = ? AND device_id = ?").run(zoneId, id);
    db.prepare("DELETE FROM geofences WHERE id = ? AND device_id = ?").run(zoneId, id);
    return reply.send({ deleted: true });
  });
}
