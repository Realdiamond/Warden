#!/usr/bin/env bash
# Test Load everything loader live on AWS for G (read-only)
# run: 1797007954.626
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");

function loadEnv(p) {
  const out = {};
  for (const line of fs.readFileSync(p, "utf8").split("\n")) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) out[m[1]] = m[2].trim();
  }
  return out;
}
const env = loadEnv("/etc/andsv.env");
const KEY = Buffer.from(env.ANDSV_ENCRYPTION_KEY, "hex");
const KEY_CF = env.ANDSV_ENCRYPTION_KEY_CF
  ? Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex")
  : null;

function tryDecryptWithKey(blob, key) {
  const parts = blob.split(".");
  if (parts.length === 3) {
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(Buffer.from(parts[1], "base64"));
    return JSON.parse(Buffer.concat([d.update(Buffer.from(parts[2], "base64")), d.final()]).toString("utf8"));
  }
  if (parts.length === 2) {
    const ct = Buffer.from(parts[1], "base64");
    if (ct.length < 16) throw new Error("malformed ciphertext");
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(ct.subarray(ct.length - 16));
    return JSON.parse(Buffer.concat([d.update(ct.subarray(0, ct.length - 16)), d.final()]).toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function decryptJson(blob) {
  try { return tryDecryptWithKey(blob, KEY); }
  catch (e) {
    if (KEY_CF && e instanceof Error && e.message !== "malformed ciphertext") return tryDecryptWithKey(blob, KEY_CF);
    throw e;
  }
}

const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const PAGE = 500;
// Dec 10, 2026 in Africa/Lagos (UTC+1): 00:00 local = 23:00Z the day before.
const Y_FROM = "2026-12-09T23:00:00.000Z";
const Y_TO = "2026-12-10T23:00:00.000Z";
const ALL_FROM = "0000-01-01T00:00:00.000Z";

function inRange(at, from, to) { return at >= from && at < to; }

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const out = {};

  // Indexes on events (drives paging speed).
  out.indexes = db.prepare(
    "SELECT name, tbl_name FROM sqlite_master WHERE type='index' AND tbl_name='events'"
  ).all().map((r) => r.name);

  // Totals for G.
  out.g_total = db.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?").get(G).c;
  out.by_kind = db.prepare(
    "SELECT kind, COUNT(*) AS c FROM events WHERE device_id = ? GROUP BY kind ORDER BY c DESC"
  ).all(G).map((r) => ({ kind: r.kind, count: r.c }));
  out.msg_by_source = db.prepare(
    "SELECT source, COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' GROUP BY source ORDER BY c DESC"
  ).all(G).map((r) => ({ source: r.source, count: r.c }));
  // By Lagos calendar day (captured_at is UTC ISO; Lagos is UTC+1).
  out.by_lagos_day = db.prepare(
    "SELECT date(captured_at, '+1 hour') AS d, COUNT(*) AS c FROM events WHERE device_id = ? GROUP BY d ORDER BY d DESC LIMIT 15"
  ).all(G).map((r) => ({ date: r.d, count: r.c }));
  out.null_date_rows = db.prepare(
    "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND date(captured_at, '+1 hour') IS NULL"
  ).get(G).c;

  // Yesterday (Dec 10 Lagos) counts by kind/source.
  out.yesterday_counts = db.prepare(
    "SELECT kind, source, COUNT(*) AS c FROM events WHERE device_id = ? AND captured_at >= ? AND captured_at < ? GROUP BY kind, source ORDER BY c DESC"
  ).all(G, Y_FROM, Y_TO).map((r) => ({ kind: r.kind, source: r.source, count: r.c }));
  out.yesterday_total = out.yesterday_counts.reduce((s, r) => s + r.count, 0);
  // Distinct chat conversations on Dec 10 Lagos, and how many of them also
  // have messages before Dec 10 (so "Load older messages" would still be
  // needed inside that conversation after a Yesterday-only load).
  const yConvs = db.prepare(
    "SELECT DISTINCT payload FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' AND captured_at >= ? AND captured_at < ?"
  ).all(G, Y_FROM, Y_TO);
  // Decrypt just enough to get conversation names for Dec 10 chat rows.
  const dec10 = db.prepare(
    "SELECT payload, encrypted, captured_at FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' AND captured_at >= ? AND captured_at < ?"
  ).all(G, Y_FROM, Y_TO);
  const convNames = new Map();
  for (const r of dec10) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) { continue; }
    const name = (p.conversation || p.sender || "Unknown") + "|" + (p.app || "Unknown");
    if (!convNames.has(name)) convNames.set(name, { name, app: p.app || "Unknown", count: 0, first: r.captured_at, last: r.captured_at });
    const c = convNames.get(name);
    c.count += 1;
    c.last = r.captured_at;
  }
  out.yesterday_chat_conversations = convNames.size;
  out.yesterday_chat_top = [...convNames.values()].sort((a, b) => b.count - a.count).slice(0, 5);
  const beforeNames = new Set();
  const beforeRows = db.prepare(
    "SELECT payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' AND captured_at < ?"
  ).all(G, Y_FROM);
  for (const r of beforeRows) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) { continue; }
    beforeNames.add((p.conversation || p.sender || "Unknown") + "|" + (p.app || "Unknown"));
  }
  out.yesterday_convs_with_older_messages = [...convNames.keys()].filter((k) => beforeNames.has(k)).length;

  // Decrypt throughput sample: time decrypting the 2000 newest message rows.
  const sample = db.prepare(
    "SELECT payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' ORDER BY captured_at DESC, id DESC LIMIT 2000"
  ).all(G);
  let t0 = Date.now();
  let decOk = 0;
  for (const r of sample) {
    try { if (r.encrypted) decryptJson(r.payload); else JSON.parse(r.payload); decOk += 1; } catch (e) {}
  }
  const sampleMs = Date.now() - t0;
  out.decrypt_sample = { rows: sample.length, ok: decOk, ms: sampleMs, rows_per_sec: Math.round(sample.length / (sampleMs / 1000)) };

  // Loader simulation: same SQL as the server endpoint, same loop as the
  // dashboard loader. withDecrypt=true mirrors the real server (it decrypts
  // every row it returns); withDecrypt=false selects id/captured_at only.
  function simulate(kind, source, fromISO, toISO, pageCap, withDecrypt) {
    const conds = ["device_id = ?"];
    const baseArgs = [G];
    if (kind) { conds.push("kind = ?"); baseArgs.push(kind); }
    if (source) { conds.push("source = ?"); baseArgs.push(source); }
    const cols = withDecrypt ? "id, kind, captured_at, payload, encrypted" : "id, captured_at";
    const sql = "SELECT " + cols + " FROM events WHERE " + conds.join(" AND ")
      + " AND (captured_at < ? OR (captured_at = ? AND id < ?))"
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    const sqlFirst = "SELECT " + cols + " FROM events WHERE " + conds.join(" AND ")
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    let before = null, beforeId = null, pages = 0, fetched = 0, kept = 0, end = "cap";
    const start = Date.now();
    while (pages < pageCap) {
      const rows = before
        ? db.prepare(sql).all(...baseArgs, before, before, beforeId)
        : db.prepare(sqlFirst).all(...baseArgs);
      fetched += rows.length;
      for (const r of rows) {
        if (withDecrypt) {
          try { if (r.encrypted) decryptJson(r.payload); else JSON.parse(r.payload); } catch (e) {}
        }
        if (inRange(r.captured_at, fromISO, toISO)) kept += 1;
      }
      pages += 1;
      if (rows.length < PAGE) { end = "exhausted"; break; }
      const oldest = rows[rows.length - 1];
      if (oldest.captured_at < fromISO) { end = "early-stop"; break; }
      before = oldest.captured_at;
      beforeId = oldest.id;
    }
    if (pages >= pageCap && end === "cap") end = "cap-hit";
    return { kind: kind || "all", source: source || "", pages, fetched, kept, ms: Date.now() - start, end, hit_cap: end === "cap-hit" };
  }

  const feeds = [
    { kind: "message", source: "chat", cap: 200 },
    { kind: "message", source: "notification", cap: 200 },
    { kind: "call", source: null, cap: 40 },
    { kind: "location", source: null, cap: 40 },
    { kind: "media", source: null, cap: 40 },
    { kind: "app_usage", source: null, cap: 40 },
    { kind: "geofence", source: null, cap: 40 },
  ];
  out.yesterday_sim = [];
  for (const f of feeds) {
    out.yesterday_sim.push(simulate(f.kind, f.source, Y_FROM, Y_TO, f.cap, true));
  }
  out.yesterday_sim_total_ms = out.yesterday_sim.reduce((s, r) => s + r.ms, 0);
  out.yesterday_sim_total_kept = out.yesterday_sim.reduce((s, r) => s + r.kept, 0);

  out.alldays_sim = [];
  for (const f of feeds) {
    out.alldays_sim.push(simulate(f.kind, f.source, ALL_FROM, "9999-12-31T23:59:59.999Z", f.cap, false));
  }
  out.alldays_sim_total_ms = out.alldays_sim.reduce((s, r) => s + r.ms, 0);
  out.alldays_sim_total_kept = out.alldays_sim.reduce((s, r) => s + r.kept, 0);

  // State-cap effect for All days: calls/locations/media/geofence state keeps
  // newest 50,000 per kind; chat/notification state is uncapped (mergeMsgs).
  // Fetched counts above are what the loader pulls; state keeps min(fetched, 50000) for capped kinds.
  console.log("LOAD_TEST " + JSON.stringify(out));
} catch (e) {
  console.log("LOAD_TEST " + JSON.stringify({ error: String((e && e.message) || e) }));
  process.exit(1);
}

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
