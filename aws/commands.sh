#!/usr/bin/env bash
# Search Cloudflare export for odk (read-only)
# run: 1797020833.036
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
if (!env.ANDSV_ENCRYPTION_KEY_CF) {
  console.log("SEARCH_RESULT " + JSON.stringify({ error: "no Cloudflare key on EC2" }));
  process.exit(1);
}
const KEY_CF = Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex");

// Cloudflare Worker format only: iv_base64.ciphertext_base64, auth tag is
// the last 16 bytes of the ciphertext (Web Crypto appends it).
function decryptCf(blob) {
  const parts = blob.split(".");
  if (parts.length !== 2) throw new Error("malformed ciphertext");
  const ivB = parts[0], ctB = parts[1];
  if (!ivB || !ctB) throw new Error("malformed ciphertext");
  const ct = Buffer.from(ctB, "base64");
  if (ct.length < 16) throw new Error("malformed ciphertext");
  const tag = ct.subarray(ct.length - 16);
  const data = ct.subarray(0, ct.length - 16);
  const d = createDecipheriv("aes-256-gcm", KEY_CF, Buffer.from(ivB, "base64"));
  d.setAuthTag(tag);
  const dec = Buffer.concat([d.update(data), d.final()]);
  return JSON.parse(dec.toString("utf8"));
}

const SQL_FILE = "/tmp/andsv-export-2026-12-11.sql";
const SCRATCH_DB = "/tmp/cf-export-search.db";
const NEEDLE = "odk";
const MAX_DETAIL = 50;

function snippetFor(text, idx) {
  const clean = String(text).replace(/[\r\n]+/g, " ");
  if (idx < 0) return clean.slice(0, 80);
  const start = Math.max(0, idx - 40);
  const end = Math.min(clean.length, idx + NEEDLE.length + 40);
  return (start > 0 ? "..." : "") + clean.slice(start, end) + (end < clean.length ? "..." : "");
}

try {
  if (!fs.existsSync(SQL_FILE)) {
    console.log("SEARCH_RESULT " + JSON.stringify({ error: "export SQL file not on EC2: " + SQL_FILE }));
    process.exit(1);
  }
  if (fs.existsSync(SCRATCH_DB)) fs.unlinkSync(SCRATCH_DB);
  const scratch = new DatabaseSync(SCRATCH_DB);
  scratch.exec("PRAGMA journal_mode = OFF;");
  scratch.exec("PRAGMA synchronous = OFF;");
  const sql = fs.readFileSync(SQL_FILE, "utf8");
  scratch.exec(sql);

  const totalEvents = scratch.prepare("SELECT COUNT(*) AS c FROM events").get().c;
  const devices = {};
  for (const d of scratch.prepare("SELECT id, name FROM devices").all()) {
    devices[d.id] = d.name || d.id;
  }
  const byDeviceTotal = scratch.prepare(
    "SELECT device_id AS d, COUNT(*) AS c FROM events GROUP BY device_id"
  ).all().map((r) => ({ device: devices[r.d] || r.d, device_id: r.d, events: r.c }));

  const rows = scratch.prepare(
    "SELECT id, device_id, kind, captured_at, received_at, payload, encrypted, source"
    + " FROM events WHERE kind = 'message' ORDER BY captured_at, id"
  ).all();

  const scanned = { total: 0, by_device: {} };
  let decryptFailed = 0;
  let unencrypted = 0;
  let nonObjectPayload = 0;
  const matches = [];
  const byConv = {};
  const byDate = {};
  const byApp = {};

  for (const r of rows) {
    const devName = devices[r.device_id] || r.device_id;
    scanned.total += 1;
    scanned.by_device[devName] = (scanned.by_device[devName] || 0) + 1;
    let p;
    try {
      p = r.encrypted ? decryptCf(r.payload) : JSON.parse(r.payload);
      if (!r.encrypted) unencrypted += 1;
    } catch (e) {
      decryptFailed += 1;
      continue;
    }
    if (!p || typeof p !== "object") { nonObjectPayload += 1; continue; }
    const text = typeof p.text === "string" ? p.text : "";
    const sender = typeof p.sender === "string" ? p.sender : "";
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    const idx = text.toLowerCase().indexOf(NEEDLE);
    let field = null;
    if (idx >= 0) field = "text";
    else if (sender.toLowerCase().indexOf(NEEDLE) >= 0) field = "sender";
    else if (conv.toLowerCase().indexOf(NEEDLE) >= 0) field = "conversation";
    if (!field) continue;
    const name = conv || sender || "Unknown";
    const key = devName + "|" + app + "|" + name;
    const day = String(r.captured_at).slice(0, 10);
    byDate[day] = (byDate[day] || 0) + 1;
    byApp[app] = (byApp[app] || 0) + 1;
    if (!byConv[key]) {
      byConv[key] = { device: devName, app: app, conversation: name, count: 0, firstAt: r.captured_at, lastAt: r.captured_at };
    }
    byConv[key].count += 1;
    byConv[key].lastAt = r.captured_at;
    if (matches.length < MAX_DETAIL) {
      matches.push({
        device: devName, id: r.id, captured_at: r.captured_at, received_at: r.received_at,
        app: app, conversation: name, sender: sender,
        direction: typeof p.direction === "string" ? p.direction : "",
        matched_field: field,
        matched_value: field === "sender" ? sender : (field === "conversation" ? conv : ""),
        snippet: snippetFor(text, idx),
      });
    }
  }
  const byConversation = Object.values(byConv).sort((a, b) => b.count - a.count);
  const byDay = Object.keys(byDate).sort().map((d) => ({ date: d, count: byDate[d] }));
  const byAppList = Object.entries(byApp).sort((a, b) => b[1] - a[1]).map(([app, count]) => ({ app, count }));
  scratch.close();
  try { fs.unlinkSync(SCRATCH_DB); } catch (_) {}
  console.log("SEARCH_RESULT " + JSON.stringify({
    source: "cloudflare D1 export 2026-12-11 07:01 WAT (/tmp/andsv-export-2026-12-11.sql)",
    total_events_in_export: totalEvents,
    events_by_device: byDeviceTotal,
    scanned: scanned, decrypt_failed: decryptFailed, unencrypted: unencrypted,
    non_object_payload: nonObjectPayload,
    matches_total: byConversation.reduce((s, c) => s + c.count, 0),
    matches_detail_shown: matches.length, matches: matches,
    by_conversation: byConversation, by_date: byDay, by_app: byAppList,
  }));
} catch (e) {
  console.log("SEARCH_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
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
