#!/usr/bin/env bash
# Odk live PDF: full threads from Cloudflare export
# run: 1797021509.736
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
  console.log("THREADS_RESULT " + JSON.stringify({ error: "no Cloudflare key on EC2" }));
  process.exit(1);
}
const KEY_CF = Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex");

function decryptCf(blob) {
  const parts = blob.split(".");
  if (parts.length !== 2) throw new Error("malformed ciphertext");
  const ct = Buffer.from(parts[1], "base64");
  if (ct.length < 16) throw new Error("malformed ciphertext");
  const tag = ct.subarray(ct.length - 16);
  const data = ct.subarray(0, ct.length - 16);
  const d = createDecipheriv("aes-256-gcm", KEY_CF, Buffer.from(parts[0], "base64"));
  d.setAuthTag(tag);
  return JSON.parse(Buffer.concat([d.update(data), d.final()]).toString("utf8"));
}

const SQL_FILE = "/tmp/andsv-export-2026-12-11.sql";
const SCRATCH_DB = "/tmp/cf-export-threads.db";
const NEEDLE = "odk";
// SSM output truncates long stdout (the previous full-threads return was
// cut mid-JSON at ~24KB), so keep every return small: compact message
// objects and at most 60 messages per conversation per run. Larger
// threads are returned as counts here and fetched in chunks separately.
const SMALL_MAX = 60;

try {
  if (!fs.existsSync(SQL_FILE)) {
    console.log("THREADS_RESULT " + JSON.stringify({ error: "export SQL file not on EC2" }));
    process.exit(1);
  }
  if (fs.existsSync(SCRATCH_DB)) fs.unlinkSync(SCRATCH_DB);
  const scratch = new DatabaseSync(SCRATCH_DB);
  scratch.exec("PRAGMA journal_mode = OFF;");
  scratch.exec("PRAGMA synchronous = OFF;");
  scratch.exec(fs.readFileSync(SQL_FILE, "utf8"));

  const devices = {};
  for (const d of scratch.prepare("SELECT id, name FROM devices").all()) {
    devices[d.id] = d.name || d.id;
  }
  const rows = scratch.prepare(
    "SELECT id, device_id, kind, captured_at, received_at, payload, encrypted, source"
    + " FROM events WHERE kind = 'message' ORDER BY captured_at, id"
  ).all();

  let scanned = 0, decryptFailed = 0;
  const threads = {};   // key -> {device, app, conversation, messages: []}
  const matchCount = {}; // key -> n matches
  for (const r of rows) {
    scanned += 1;
    let p;
    try {
      p = r.encrypted ? decryptCf(r.payload) : JSON.parse(r.payload);
    } catch (e) { decryptFailed += 1; continue; }
    if (!p || typeof p !== "object") continue;
    const text = typeof p.text === "string" ? p.text : "";
    const sender = typeof p.sender === "string" ? p.sender : "";
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    const key = (devices[r.device_id] || r.device_id) + "|" + app + "|" + (conv || sender || "Unknown");
    if (!threads[key]) {
      threads[key] = { device: devices[r.device_id] || r.device_id, app, conversation: conv || sender || "Unknown", messages: [] };
    }
    threads[key].messages.push({
      t: r.captured_at,
      s: sender, d: typeof p.direction === "string" ? p.direction : "",
      x: text,
    });
    if (text.toLowerCase().includes(NEEDLE)
        || sender.toLowerCase().includes(NEEDLE)
        || conv.toLowerCase().includes(NEEDLE)) {
      matchCount[key] = (matchCount[key] || 0) + 1;
    }
  }
  scratch.close();
  try { fs.unlinkSync(SCRATCH_DB); } catch (_) {}

  const out = { source: "cloudflare D1 export 2026-12-11 07:01 WAT",
    scanned_messages: scanned, decrypt_failed: decryptFailed,
    conversations: [] };
  let totalMatches = 0, totalThreadMessages = 0;
  for (const key of Object.keys(threads).sort()) {
    const n = matchCount[key] || 0;
    if (!n) continue;
    const t = threads[key];
    totalMatches += n;
    totalThreadMessages += t.messages.length;
    const conv = { device: t.device, app: t.app, conversation: t.conversation,
      matches: n, thread_messages: t.messages.length,
      first_at: t.messages[0].t, last_at: t.messages[t.messages.length - 1].t };
    if (t.messages.length <= SMALL_MAX) conv.messages = t.messages;
    else conv.messages = null; // large thread: fetch in chunks separately
    out.conversations.push(conv);
  }
  out.matches_total = totalMatches;
  out.total_thread_messages = totalThreadMessages;
  console.log("THREADS_RESULT " + JSON.stringify(out));
} catch (e) {
  console.log("THREADS_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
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
