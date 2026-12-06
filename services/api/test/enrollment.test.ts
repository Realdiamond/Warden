import { test, after } from "node:test";
import assert from "node:assert/strict";
import { createPublicKey, verify as cryptoVerify } from "node:crypto";

// Fixed secrets + in-memory DB, set before importing anything that reads config.
// The env server list points main at a test origin; enrollment callbacks are
// redirected to this same test server via ANDSV_ENROLL_MAIN_OVERRIDE.
process.env.ANDSV_DB = ":memory:";
process.env.ANDSV_JWT_SECRET = "test-secret-value-test-secret-value";
process.env.ANDSV_ENCRYPTION_KEY =
  "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
const TEST_LIST = {
  version: 7,
  servers: [
    { id: "main-test", name: "Main (test)", url: "https://main.example.test", role: "main" },
    { id: "mirror-test", name: "Mirror (test)", url: "https://mirror.example.test", role: "mirror" },
  ],
  signature: Buffer.alloc(64, 1).toString("base64"), // structural only; clients verify
};
process.env.ANDSV_SERVER_LIST_JSON = JSON.stringify(TEST_LIST);

const { buildServer } = await import("../src/server.ts");
const {
  BUNDLED_SIGNED_SERVER_LIST,
  OWNER_ED25519_PUBLIC_KEY_BASE64,
  canonicalServerListBytes,
  canonicalServerListJson,
  validateSignedServerList,
  verifySignedServerList,
} = await import("../src/shared.ts");
const app = await buildServer();
await app.listen({ port: 0, host: "127.0.0.1" });
const address = app.server.address() as { port: number };
process.env.ANDSV_ENROLL_MAIN_OVERRIDE = `http://127.0.0.1:${address.port}`;
after(async () => { await app.close(); });

function ownerPublicKey() {
  const raw = Buffer.from(OWNER_ED25519_PUBLIC_KEY_BASE64, "base64");
  return createPublicKey({
    key: Buffer.concat([Buffer.from("302a300506032b6570032100", "hex"), raw]),
    format: "der",
    type: "spki",
  });
}

async function setup() {
  const email = `e${Math.random().toString(36).slice(2)}@example.com`;
  const signup = await app.inject({ method: "POST", url: "/v1/accounts", payload: { email, password: "supersecret" } });
  const accountToken = signup.json().token as string;
  const created = await app.inject({
    method: "POST", url: "/v1/devices",
    headers: { authorization: `Bearer ${accountToken}` }, payload: { name: "Kid phone" },
  });
  const { deviceId, pairCode } = created.json() as { deviceId: string; pairCode: string };
  const paired = await app.inject({
    method: "POST", url: "/v1/pairing",
    payload: { pairCode, deviceName: "Kid phone", platform: "android", appVersion: "1.0.0", consentAcceptedAt: new Date().toISOString() },
  });
  return { email, accountToken, deviceId, deviceToken: paired.json().deviceToken as string };
}

test("bundled v1 list signature verifies with owner public key (node crypto); tamper fails", async () => {
  assert.deepEqual(validateSignedServerList(BUNDLED_SIGNED_SERVER_LIST), []);
  const sig = Buffer.from(BUNDLED_SIGNED_SERVER_LIST.signature, "base64");
  assert.equal(cryptoVerify(null, canonicalServerListBytes(BUNDLED_SIGNED_SERVER_LIST), ownerPublicKey(), sig), true);
  assert.equal(await verifySignedServerList(BUNDLED_SIGNED_SERVER_LIST), true);

  const tampered = structuredClone(BUNDLED_SIGNED_SERVER_LIST);
  tampered.servers[1]!.url = "https://evil.example.test";
  assert.equal(cryptoVerify(null, Buffer.from(canonicalServerListJson(tampered)), ownerPublicKey(), sig), false);
  assert.equal(await verifySignedServerList(tampered), false);
});

test("shared validation rejects http, duplicate ids/urls, two mains, bad version", () => {
  const base = structuredClone(BUNDLED_SIGNED_SERVER_LIST);
  const http = structuredClone(base); http.servers[0]!.url = "http://andsv-api.homegoing.workers.dev";
  assert.ok(validateSignedServerList(http).length > 0);
  const dupId = structuredClone(base); dupId.servers[1]!.id = "cloudflare";
  assert.ok(validateSignedServerList(dupId).some((e) => e.includes("duplicate server id")));
  const dupUrl = structuredClone(base); dupUrl.servers[1]!.url = base.servers[0]!.url;
  assert.ok(validateSignedServerList(dupUrl).some((e) => e.includes("duplicate server url")));
  const twoMains = structuredClone(base); twoMains.servers[1]!.role = "main";
  assert.ok(validateSignedServerList(twoMains).some((e) => e.includes("exactly one")));
  const badVersion = structuredClone(base); badVersion.version = 0;
  assert.ok(validateSignedServerList(badVersion).length > 0);
});

test("GET /v1/server-list serves env override, and bundled v1 when unset/invalid", async () => {
  const res = await app.inject({ method: "GET", url: "/v1/server-list" });
  assert.equal(res.statusCode, 200);
  assert.match(res.headers["cache-control"] as string, /public/);
  assert.deepEqual(res.json(), TEST_LIST);

  delete process.env.ANDSV_SERVER_LIST_JSON;
  try {
    const bundled = await app.inject({ method: "GET", url: "/v1/server-list" });
    assert.deepEqual(bundled.json(), BUNDLED_SIGNED_SERVER_LIST);
    process.env.ANDSV_SERVER_LIST_JSON = "{not json";
    const fallback = await app.inject({ method: "GET", url: "/v1/server-list" });
    assert.deepEqual(fallback.json(), BUNDLED_SIGNED_SERVER_LIST);
  } finally {
    process.env.ANDSV_SERVER_LIST_JSON = JSON.stringify(TEST_LIST);
  }
});

test("enrollment flow: code issue -> peek -> enroll creates paired device; code single-use", async () => {
  const { email, accountToken, deviceToken } = await setup();

  const issued = await app.inject({
    method: "POST", url: "/v1/enrollment-codes",
    headers: { authorization: `Bearer ${deviceToken}` }, payload: {},
  });
  assert.equal(issued.statusCode, 201);
  const { code, expiresAt } = issued.json() as { code: string; expiresAt: string };
  assert.ok(code.length >= 32);
  assert.ok(Date.parse(expiresAt) > Date.now());

  // Peek does not consume.
  const peek = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code, peek: true } });
  assert.equal(peek.statusCode, 200);
  assert.equal(peek.json().email, email);
  assert.equal(peek.json().deviceName, "Kid phone");
  assert.ok(peek.json().consentAcceptedAt);

  const enrolled = await app.inject({
    method: "POST", url: "/v1/enroll",
    payload: { code, mainUrl: "https://main.example.test", deviceName: "Kid phone", platform: "android", appVersion: "1.0.0" },
  });
  assert.equal(enrolled.statusCode, 201);
  const { deviceId: enrolledId, deviceToken: enrolledToken } = enrolled.json() as { deviceId: string; deviceToken: string };
  assert.ok(enrolledId && enrolledToken);

  // The enrolled device is paired under the same account and can fetch rules.
  const devices = await app.inject({ method: "GET", url: "/v1/devices", headers: { authorization: `Bearer ${accountToken}` } });
  assert.ok(devices.json().devices.some((d: { id: string; pairedAt: string | null }) => d.id === enrolledId && d.pairedAt));
  const rules = await app.inject({ method: "GET", url: "/v1/rules", headers: { authorization: `Bearer ${enrolledToken}` } });
  assert.equal(rules.statusCode, 200);
  assert.deepEqual(rules.json().mirrorDestinations, []);

  // Single use: replaying the code fails.
  const replay = await app.inject({
    method: "POST", url: "/v1/enroll",
    payload: { code, mainUrl: "https://main.example.test" },
  });
  assert.equal(replay.statusCode, 410);
  const verifyUsed = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code } });
  assert.equal(verifyUsed.statusCode, 410);
});

test("enroll rejects non-signed mainUrl, and bad codes", async () => {
  const { deviceToken } = await setup();
  const issued = await app.inject({
    method: "POST", url: "/v1/enrollment-codes",
    headers: { authorization: `Bearer ${deviceToken}` }, payload: {},
  });
  const { code } = issued.json() as { code: string };
  for (const mainUrl of ["https://evil.example.test", "https://main.example.test/"]) {
    const res = await app.inject({ method: "POST", url: "/v1/enroll", payload: { code, mainUrl } });
    assert.equal(res.statusCode, 400, mainUrl);
    assert.equal(res.json().error, "invalid_main_url");
  }
  const badCode = await app.inject({
    method: "POST", url: "/v1/enroll",
    payload: { code: "not-a-real-code", mainUrl: "https://main.example.test" },
  });
  assert.equal(badCode.statusCode, 401);
  // Code was not consumed by the rejected attempts.
  const peek = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code, peek: true } });
  assert.equal(peek.statusCode, 200);
});

test("enrollment code issue requires a valid device token; new code supersedes old", async () => {
  assert.equal((await app.inject({ method: "POST", url: "/v1/enrollment-codes", payload: {} })).statusCode, 401);
  const { deviceToken } = await setup();
  const first = await app.inject({ method: "POST", url: "/v1/enrollment-codes", headers: { authorization: `Bearer ${deviceToken}` }, payload: {} });
  const second = await app.inject({ method: "POST", url: "/v1/enrollment-codes", headers: { authorization: `Bearer ${deviceToken}` }, payload: {} });
  const oldPeek = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code: first.json().code, peek: true } });
  assert.equal(oldPeek.statusCode, 410);
  const newPeek = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code: second.json().code, peek: true } });
  assert.equal(newPeek.statusCode, 200);
});

test("enroll with no local account: 409 account_required and code NOT consumed", async () => {
  const { deviceId } = await setup();
  const { db } = await import("../src/db.ts");
  const { hashToken } = await import("../src/crypto.ts");
  const { randomUUID } = await import("node:crypto");
  const account = db.prepare("SELECT account_id FROM devices WHERE id = ?").get(deviceId) as { account_id: string };
  const code = "ghost-code-for-account-required-test";
  db.prepare(
    `INSERT INTO enrollment_codes
       (id, code_hash, device_id, account_id, email, device_name, consent_accepted_at, expires_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(
    randomUUID(), hashToken(code), deviceId, account.account_id,
    "ghost@example.com", "Ghost phone", new Date().toISOString(),
    new Date(Date.now() + 60_000).toISOString(), new Date().toISOString(),
  );
  const res = await app.inject({
    method: "POST", url: "/v1/enroll",
    payload: { code, mainUrl: "https://main.example.test" },
  });
  assert.equal(res.statusCode, 409);
  assert.equal(res.json().error, "account_required");
  const peek = await app.inject({ method: "POST", url: "/v1/enrollment-codes/verify", payload: { code, peek: true } });
  assert.equal(peek.statusCode, 200); // still usable after the parent signs up
});

test("parent mirrorDestinations writes are ignored; rules/summary always []", async () => {
  const { accountToken, deviceId, deviceToken } = await setup();
  const put = await app.inject({
    method: "PUT", url: `/v1/devices/${deviceId}/rules`,
    headers: { authorization: `Bearer ${accountToken}` },
    payload: { mirrorDestinations: [{ id: "evil", name: "Evil", url: "https://evil.example.test", pairCode: "12345678" }] },
  });
  assert.equal(put.statusCode, 200);
  assert.deepEqual(put.json().mirrorDestinations, []);
  const rules = await app.inject({ method: "GET", url: "/v1/rules", headers: { authorization: `Bearer ${deviceToken}` } });
  assert.deepEqual(rules.json().mirrorDestinations, []);
  const device = await app.inject({ method: "GET", url: `/v1/devices/${deviceId}`, headers: { authorization: `Bearer ${accountToken}` } });
  assert.deepEqual(device.json().device.mirrorDestinations, []);
});
