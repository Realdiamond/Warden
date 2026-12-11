import { test } from "node:test";
import assert from "node:assert/strict";

// Fixed secrets + in-memory DB, set before importing anything that reads config.
process.env.ANDSV_DB = ":memory:";
process.env.ANDSV_JWT_SECRET = "test-jwt-secret-for-cld-tests-only";
process.env.ANDSV_ENCRYPTION_KEY =
  "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

const { buildServer } = await import("../src/server.ts");

const app = await buildServer();

let setupCount = 0;
async function setupDevice() {
  setupCount += 1;
  const signup = await app.inject({
    method: "POST",
    url: "/v1/accounts",
    payload: { email: `cld-parent-${setupCount}@example.com`, password: "supersecret" },
  });
  assert.equal(signup.statusCode, 201);
  const accountToken = signup.json().token as string;

  const created = await app.inject({
    method: "POST",
    url: "/v1/devices",
    headers: { authorization: `Bearer ${accountToken}` },
    payload: { name: "G phone" },
  });
  assert.equal(created.statusCode, 201);
  const { deviceId, pairCode } = created.json() as { deviceId: string; pairCode: string };

  const paired = await app.inject({
    method: "POST",
    url: "/v1/pairing",
    payload: {
      pairCode,
      deviceName: "G phone",
      platform: "android",
      appVersion: "0.8.22",
      consentAcceptedAt: new Date().toISOString(),
    },
  });
  assert.equal(paired.statusCode, 201);
  const deviceToken = paired.json().deviceToken as string;
  return { accountToken, deviceId, deviceToken };
}

async function postEvent(
  deviceToken: string,
  kind: string,
  capturedAt: string,
  payload: unknown,
) {
  const res = await app.inject({
    method: "POST",
    url: "/v1/events",
    headers: { authorization: `Bearer ${deviceToken}` },
    payload: { kind, capturedAt, payload },
  });
  assert.equal(res.statusCode, 201, JSON.stringify(res.json()));
}

test("/cld serves the backup page and /cld/data needs a login", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  assert.match(page.headers["content-type"] ?? "", /text\/html/);
  assert.match(page.body, /Cloudflare backup/);

  const noAuth = await app.inject({ method: "GET", url: "/cld/data" });
  assert.equal(noAuth.statusCode, 401);
});

test("/cld/data shows only the backup window, decrypted", async () => {
  const { accountToken, deviceId, deviceToken } = await setupDevice();

  // Backup window: captured before 8 Dec 2026.
  await postEvent(deviceToken, "message", "2026-12-02T13:43:56.394Z", {
    app: "com.whatsapp",
    text: "Alright you will see me soon",
    sender: "Mum",
    source: "chat",
    direction: "in",
    conversation: "Mum",
  });
  await postEvent(deviceToken, "location", "2026-12-03T09:00:00.000Z", {
    lat: 6.5244,
    lon: 3.3792,
    accuracyM: 12,
  });
  // Live window: captured 9 Dec, must not appear on /cld.
  await postEvent(deviceToken, "message", "2026-12-09T10:00:00.000Z", {
    app: "com.whatsapp",
    text: "live message, not backup",
    sender: "Mum",
    source: "chat",
    direction: "in",
    conversation: "Mum",
  });

  const res = await app.inject({
    method: "GET",
    url: `/cld/data?device=${deviceId}&kind=message&limit=50`,
    headers: { authorization: `Bearer ${accountToken}` },
  });
  assert.equal(res.statusCode, 200);
  const body = res.json() as {
    total: number;
    byKind: { kind: string; count: number }[];
    byDay: { day: string; count: number }[];
    events: { kind: string; payload: { text?: string } }[];
    device: { id: string };
  };
  assert.equal(body.device.id, deviceId);
  assert.equal(body.total, 2, "only the two backup-window events count");
  assert.deepEqual(
    body.byKind.map((r) => [r.kind, r.count]).sort(),
    [["location", 1], ["message", 1]],
  );
  assert.deepEqual(
    body.byDay.map((r) => [r.day, r.count]),
    [["2026-12-03", 1], ["2026-12-02", 1]],
  );
  assert.equal(body.events.length, 1, "message list shows only the backup message");
  assert.equal(body.events[0]?.payload.text, "Alright you will see me soon");

  // Kind filter off: both backup events, live one still excluded.
  const all = await app.inject({
    method: "GET",
    url: `/cld/data?device=${deviceId}&limit=50`,
    headers: { authorization: `Bearer ${accountToken}` },
  });
  assert.equal((all.json() as { events: unknown[] }).events.length, 2);
});

test("/cld/conversations groups the backup window like the dashboard chat list", async () => {
  const { accountToken, deviceId, deviceToken } = await setupDevice();

  const msg = async (capturedAt: string, text: string, conversation: string, app = "com.whatsapp") => {
    await postEvent(deviceToken, "message", capturedAt, {
      app,
      text,
      sender: conversation,
      source: "chat",
      direction: "in",
      conversation,
    });
  };
  // Two conversations in the backup window, Mum newest, Dad older.
  await msg("2026-12-02T10:00:00.000Z", "hi mum", "Mum");
  await msg("2026-12-02T13:43:56.394Z", "Alright you will see me soon", "Mum");
  await msg("2026-12-03T09:00:00.000Z", "hello dad", "Dad");
  // Live window message must not create or join a conversation here.
  await msg("2026-12-09T10:00:00.000Z", "live message, not backup", "Mum");

  const res = await app.inject({
    method: "GET",
    url: `/cld/conversations?device=${deviceId}`,
    headers: { authorization: `Bearer ${accountToken}` },
  });
  assert.equal(res.statusCode, 200);
  const body = res.json() as {
    totalMessages: number;
    conversations: { key: string; app: string; name: string; count: number; lastText: string; lastAt: string }[];
  };
  assert.equal(body.totalMessages, 3, "only backup-window messages count");
  assert.equal(body.conversations.length, 2);
  // Most recently active first: Dad (Dec 3) before Mum (Dec 2).
  assert.equal(body.conversations[0]?.name, "Dad");
  assert.equal(body.conversations[0]?.count, 1);
  assert.equal(body.conversations[0]?.lastText, "hello dad");
  assert.equal(body.conversations[1]?.name, "Mum");
  assert.equal(body.conversations[1]?.count, 2);
  assert.equal(body.conversations[1]?.lastText, "Alright you will see me soon");

  // Login still required.
  const noAuth = await app.inject({ method: "GET", url: "/cld/conversations" });
  assert.equal(noAuth.statusCode, 401);
});

test("/cld/conversation returns one thread oldest first, with earlier paging", async () => {
  const { accountToken, deviceId, deviceToken } = await setupDevice();

  const msg = async (capturedAt: string, text: string, conversation: string) => {
    await postEvent(deviceToken, "message", capturedAt, {
      app: "com.whatsapp",
      text,
      sender: conversation,
      source: "chat",
      direction: "in",
      conversation,
    });
  };
  await msg("2026-12-02T10:00:00.000Z", "first", "Mum");
  await msg("2026-12-02T11:00:00.000Z", "second", "Mum");
  await msg("2026-12-02T12:00:00.000Z", "third", "Mum");
  await msg("2026-12-02T11:30:00.000Z", "not mum", "Dad");
  await msg("2026-12-09T10:00:00.000Z", "live, not backup", "Mum");

  const base = `/cld/conversation?device=${deviceId}&app=com.whatsapp&name=Mum`;
  const first = await app.inject({
    method: "GET",
    url: `${base}&limit=2`,
    headers: { authorization: `Bearer ${accountToken}` },
  });
  assert.equal(first.statusCode, 200);
  const firstBody = first.json() as {
    total: number;
    messages: { text: string }[];
    nextBefore: string | null;
    nextBeforeId: string | null;
  };
  assert.equal(firstBody.total, 3, "live and Dad messages excluded");
  // Newest two, displayed oldest first.
  assert.deepEqual(
    firstBody.messages.map((m) => m.text),
    ["second", "third"],
  );
  assert.ok(firstBody.nextBefore, "older messages remain");

  const earlier = await app.inject({
    method: "GET",
    url: `${base}&limit=2&before=${encodeURIComponent(firstBody.nextBefore!)}&beforeId=${encodeURIComponent(firstBody.nextBeforeId!)}`,
    headers: { authorization: `Bearer ${accountToken}` },
  });
  const earlierBody = earlier.json() as { messages: { text: string }[]; nextBefore: string | null };
  assert.deepEqual(
    earlierBody.messages.map((m) => m.text),
    ["first"],
  );
  assert.equal(earlierBody.nextBefore, null, "no more older messages");
});

test("/cld page shell is the conversation view", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  assert.match(page.body, /Cloudflare backup/);
  assert.match(page.body, /\/cld\/conversations/);
  assert.match(page.body, /\/cld\/conversation/);
});

test("/cld page has a general search box and an in-conversation search box", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  assert.match(page.body, /id="listSearch"/);
  assert.match(page.body, /Search names and messages/);
  assert.match(page.body, /id="listSearchClear"/);
  assert.match(page.body, /id="threadSearch"/);
  assert.match(page.body, /Search in this conversation/);
  assert.match(page.body, /id="threadSearchClear"/);
  assert.match(page.body, /id="threadSearchCount"/);
});

test("/cld page says the copy is done and sign-in shows a loading state", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  assert.match(page.body, /Copy is done/);
  assert.match(page.body, /55,273 backup messages/);
  assert.match(page.body, /Signing in, please wait/);
  assert.doesNotMatch(page.body, /still running|still in progress/i);
});
