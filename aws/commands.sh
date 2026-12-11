#!/usr/bin/env bash
# Search AWS for preshy (read-only)
# run: 1796994864.557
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
    const ivB = parts[0], tagB = parts[1], dataB = parts[2];
    if (!ivB || !tagB || dataB === undefined) throw new Error("malformed ciphertext");
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    d.setAuthTag(Buffer.from(tagB, "base64"));
    const dec = Buffer.concat([d.update(Buffer.from(dataB, "base64")), d.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  if (parts.length === 2) {
    const ivB = parts[0], ctB = parts[1];
    if (!ivB || !ctB) throw new Error("malformed ciphertext");
    const ct = Buffer.from(ctB, "base64");
    if (ct.length < 16) throw new Error("malformed ciphertext");
    const tag = ct.subarray(ct.length - 16);
    const data = ct.subarray(0, ct.length - 16);
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    d.setAuthTag(tag);
    const dec = Buffer.concat([d.update(data), d.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function decryptJson(blob) {
  try {
    return tryDecryptWithKey(blob, KEY);
  } catch (e) {
    if (KEY_CF && e instanceof Error && e.message !== "malformed ciphertext") {
      return tryDecryptWithKey(blob, KEY_CF);
    }
    throw e;
  }
}

const NEEDLE = "preshy";
const CUTOFF = "2026-12-08T00:00:00.000Z";
const MAX_DETAIL = 50;

function snippetFor(text, idx) {
  const clean = String(text).replace(/[\r\n]+/g, " ");
  if (idx < 0) return clean.slice(0, 80);
  const start = Math.max(0, idx - 40);
  const end = Math.min(clean.length, idx + NEEDLE.length + 40);
  return (start > 0 ? "..." : "") + clean.slice(start, end) + (end < clean.length ? "..." : "");
}

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const rows = db.prepare(
    "SELECT id, device_id, kind, captured_at, received_at, payload, encrypted, source"
    + " FROM events WHERE kind = 'message' AND device_id IN (?, ?)"
    + " ORDER BY captured_at, id"
  ).all("7f98f21c-a5bc-428d-b83a-99849549d4b3", "2d69b1b7-867b-473a-91d3-5b0525797324");

  const scanned = { G: 0, A: 0, total: 0 };
  let decryptFailed = 0;
  let unencrypted = 0;
  const matches = [];
  const byConv = {};
  const byDate = {};
  let backupMatches = 0, liveMatches = 0;

  for (const r of rows) {
    const dev = r.device_id === "7f98f21c-a5bc-428d-b83a-99849549d4b3" ? "G" : "A";
    scanned[dev] += 1;
    scanned.total += 1;
    let p;
    try {
      p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
      if (!r.encrypted) unencrypted += 1;
    } catch (e) {
      decryptFailed += 1;
      continue;
    }
    const text = typeof p.text === "string" ? p.text : "";
    const sender = typeof p.sender === "string" ? p.sender : "";
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    const hayText = text.toLowerCase();
    const idx = hayText.indexOf(NEEDLE);
    let field = null;
    if (idx >= 0) field = "text";
    else if (sender.toLowerCase().indexOf(NEEDLE) >= 0) field = "sender";
    else if (conv.toLowerCase().indexOf(NEEDLE) >= 0) field = "conversation";
    if (!field) continue;
    const name = conv || sender || "Unknown";
    const key = dev + "|" + app + "|" + name;
    const day = String(r.captured_at).slice(0, 10);
    byDate[day] = (byDate[day] || 0) + 1;
    if (!byConv[key]) {
      byConv[key] = { device: dev, app: app, conversation: name, count: 0, firstAt: r.captured_at, lastAt: r.captured_at };
    }
    byConv[key].count += 1;
    byConv[key].lastAt = r.captured_at;
    if (String(r.captured_at) < CUTOFF) backupMatches += 1; else liveMatches += 1;
    if (matches.length < MAX_DETAIL) {
      matches.push({
        device: dev, id: r.id, captured_at: r.captured_at, received_at: r.received_at,
        app: app, conversation: name, sender: sender,
        direction: typeof p.direction === "string" ? p.direction : "",
        matched_field: field, snippet: snippetFor(text, idx),
      });
    }
  }
  const byConversation = Object.values(byConv).sort((a, b) => b.count - a.count);
  const byDay = Object.keys(byDate).sort().map((d) => ({ date: d, count: byDate[d] }));
  console.log("SEARCH_RESULT " + JSON.stringify({
    scanned: scanned, decrypt_failed: decryptFailed, unencrypted: unencrypted,
    matches_total: byConversation.reduce((s, c) => s + c.count, 0),
    matches_detail_shown: matches.length, matches: matches,
    by_conversation: byConversation, by_date: byDay,
    backup_window_matches: backupMatches, live_matches: liveMatches,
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
