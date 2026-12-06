import type { FastifyInstance } from "fastify";
import { randomUUID } from "node:crypto";
import { z } from "zod";
import { db } from "../db.ts";
import { bearerToken } from "../auth.ts";
import { randomToken, hashToken } from "../crypto.ts";
import {
  ENROLLMENT_CODE_TTL_MS,
  findServerByUrl,
  resolveSignedServerList,
} from "../shared.ts";

// Owner-signed server pipeline (server side):
// - GET /v1/server-list serves the signed list (bundled v1, or the operator's
//   ANDSV_SERVER_LIST_JSON override from tools/owner-server-list.mjs). No auth:
//   the signature is the trust anchor, clients verify it against the bundled
//   owner public key.
// - A phone paired on the main server asks for a one-time enrollment code,
//   then presents it to a mirror server from the signed list. The mirror
//   calls back to the main server to verify (peek first, so a missing local
//   account returns 409 account_required WITHOUT consuming the code), then
//   consumes the code and creates its own paired device row.
// - ANDSV_ENROLL_MAIN_OVERRIDE (tests/local only, never production) replaces
//   the callback base URL, e.g. http://127.0.0.1:<port> for a local main.

function currentServerList() {
  return resolveSignedServerList(process.env.ANDSV_SERVER_LIST_JSON);
}

interface EnrollmentRow {
  id: string;
  email: string;
  device_name: string | null;
  consent_accepted_at: string | null;
  expires_at: string;
  used_at: string | null;
}

type VerifyResult =
  | { ok: true; email: string; deviceName: string | null; consentAcceptedAt: string | null }
  | { ok: false; status: number; error: string };

/** Shared peek/consume logic for POST /v1/enrollment-codes/verify. */
function verifyEnrollmentCode(code: string, peek: boolean): VerifyResult {
  const row = db
    .prepare(
      "SELECT id, email, device_name, consent_accepted_at, expires_at, used_at FROM enrollment_codes WHERE code_hash = ?",
    )
    .get(hashToken(code)) as EnrollmentRow | undefined;
  if (!row) return { ok: false, status: 401, error: "invalid_enrollment_code" };
  if (row.used_at) return { ok: false, status: 410, error: "enrollment_code_used" };
  const now = new Date().toISOString();
  if (row.expires_at <= now) return { ok: false, status: 410, error: "enrollment_code_expired" };
  if (!peek) {
    // Atomic single-use consume: only the first caller flips used_at.
    const res = db
      .prepare("UPDATE enrollment_codes SET used_at = ? WHERE id = ? AND used_at IS NULL AND expires_at > ?")
      .run(now, row.id, now);
    if (Number(res.changes) !== 1) return { ok: false, status: 410, error: "enrollment_code_used" };
  }
  return {
    ok: true,
    email: row.email,
    deviceName: row.device_name,
    consentAcceptedAt: row.consent_accepted_at,
  };
}

async function callMainVerify(mainUrl: string, code: string, peek: boolean): Promise<VerifyResult> {
  const base = (process.env.ANDSV_ENROLL_MAIN_OVERRIDE || mainUrl).replace(/\/+$/, "");
  let res: Response;
  try {
    res = await fetch(`${base}/v1/enrollment-codes/verify`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ code, peek }),
      signal: AbortSignal.timeout(10_000),
    });
  } catch {
    return { ok: false, status: 502, error: "main_unreachable" };
  }
  const body = (await res.json().catch(() => null)) as Record<string, unknown> | null;
  if (!res.ok) {
    if (res.status === 401 || res.status === 410) {
      return {
        ok: false,
        status: res.status,
        error: typeof body?.error === "string" ? body.error : "invalid_enrollment_code",
      };
    }
    return { ok: false, status: 502, error: "main_verify_failed" };
  }
  if (!body || typeof body.email !== "string" || !body.email) {
    return { ok: false, status: 502, error: "main_verify_failed" };
  }
  return {
    ok: true,
    email: body.email,
    deviceName: typeof body.deviceName === "string" ? body.deviceName : null,
    consentAcceptedAt: typeof body.consentAcceptedAt === "string" ? body.consentAcceptedAt : null,
  };
}

export function registerEnrollmentRoutes(app: FastifyInstance): void {
  // The signed server list. Public + cacheable; the signature is the auth.
  app.get("/v1/server-list", async (_req, reply) => {
    return reply
      .header("cache-control", "public, max-age=300")
      .send(currentServerList());
  });

  // A paired phone (device-token auth) asks the main server for a one-time
  // enrollment code to present to a mirror. Bound to device + account email +
  // device name + consent. Issuing a new code supersedes unused older ones.
  app.post("/v1/enrollment-codes", async (req, reply) => {
    const token = bearerToken(req);
    if (!token) return reply.code(401).send({ error: "invalid_device_token" });
    const device = db
      .prepare(
        `SELECT d.id, d.account_id, d.name, d.consent_accepted_at, a.email
           FROM devices d JOIN accounts a ON a.id = d.account_id
          WHERE d.device_token_hash = ?`,
      )
      .get(hashToken(token)) as
      | { id: string; account_id: string; name: string | null; consent_accepted_at: string | null; email: string }
      | undefined;
    if (!device) return reply.code(401).send({ error: "invalid_device_token" });
    if (!device.consent_accepted_at) return reply.code(403).send({ error: "consent_not_recorded" });

    const code = randomToken(32); // 256-bit, stored only as a hash
    const now = Date.now();
    const expiresAt = new Date(now + ENROLLMENT_CODE_TTL_MS).toISOString();
    db.exec("BEGIN");
    try {
      db.prepare(
        "UPDATE enrollment_codes SET used_at = ? WHERE device_id = ? AND used_at IS NULL",
      ).run(new Date(now).toISOString(), device.id);
      db.prepare(
        `INSERT INTO enrollment_codes
           (id, code_hash, device_id, account_id, email, device_name, consent_accepted_at, expires_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        randomUUID(),
        hashToken(code),
        device.id,
        device.account_id,
        device.email,
        device.name,
        device.consent_accepted_at,
        expiresAt,
        new Date(now).toISOString(),
      );
      db.exec("COMMIT");
    } catch (err) {
      db.exec("ROLLBACK");
      throw err;
    }
    return reply.code(201).send({ code, expiresAt });
  });

  // Server-to-server: a mirror verifies a code against the main server.
  // { peek: true } returns the bound identity WITHOUT consuming, so the mirror
  // can check the account exists locally first; without peek it consumes.
  app.post("/v1/enrollment-codes/verify", async (req, reply) => {
    const body = z
      .object({ code: z.string().min(1).max(200), peek: z.boolean().optional() })
      .safeParse(req.body);
    if (!body.success) return reply.code(400).send({ error: "invalid_body" });
    const result = verifyEnrollmentCode(body.data.code, body.data.peek === true);
    if (!result.ok) return reply.code(result.status).send({ error: result.error });
    return reply.send({
      email: result.email,
      deviceName: result.deviceName,
      consentAcceptedAt: result.consentAcceptedAt,
    });
  });

  // The phone enrolls itself on this (mirror) server: mainUrl must exactly
  // match a server in the signed list (the code issuer; main normally, old main after a role swap), which is also the only URL this
  // server will call back to (no SSRF via a phone-supplied URL).
  app.post("/v1/enroll", async (req, reply) => {
    const body = z
      .object({
        code: z.string().min(1).max(200),
        mainUrl: z.string().min(1).max(300),
        deviceName: z.string().min(1).max(100).optional(),
        platform: z.string().min(1).max(32).optional(),
        appVersion: z.string().min(1).max(64).optional(),
      })
      .safeParse(req.body);
    if (!body.success) return reply.code(400).send({ error: "invalid_body" });
    const { code, mainUrl } = body.data;

    const main = findServerByUrl(currentServerList(), mainUrl);
    if (!main) return reply.code(400).send({ error: "invalid_main_url" });

    // Peek first: if this server has no account for the email yet, refuse
    // WITHOUT consuming the code so the parent can sign up and retry.
    const peeked = await callMainVerify(mainUrl, code, true);
    if (!peeked.ok) return reply.code(peeked.status).send({ error: peeked.error });
    if (!peeked.consentAcceptedAt || Number.isNaN(Date.parse(peeked.consentAcceptedAt))) {
      return reply.code(502).send({ error: "main_verify_failed" });
    }
    const account = db
      .prepare("SELECT id FROM accounts WHERE email = ?")
      .get(peeked.email.toLowerCase()) as { id: string } | undefined;
    if (!account) return reply.code(409).send({ error: "account_required" });

    const consumed = await callMainVerify(mainUrl, code, false);
    if (!consumed.ok) return reply.code(consumed.status).send({ error: consumed.error });
    if (consumed.email.toLowerCase() !== peeked.email.toLowerCase()) {
      return reply.code(502).send({ error: "main_verify_failed" });
    }

    const deviceId = randomUUID();
    const token = randomToken();
    const now = new Date().toISOString();
    db.prepare(
      `INSERT INTO devices
         (id, account_id, name, platform, app_version, device_token_hash, paired_at,
          consent_accepted_at, last_seen_at, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).run(
      deviceId,
      account.id,
      body.data.deviceName ?? consumed.deviceName,
      body.data.platform ?? "android",
      body.data.appVersion ?? null,
      hashToken(token),
      now,
      consumed.consentAcceptedAt,
      now,
      now,
    );
    return reply.code(201).send({ deviceId, deviceToken: token });
  });
}
