#!/usr/bin/env bash
# AWS TikTok Odk search: build full threads file on EC2
# run: 1797059274.760
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const zlib = require("node:zlib");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");

const OUT_B64 = "/tmp/odk-aws-threads-full.b64";
const SLICE_CHARS = 18000;
const NEEDLE = "odk";
const TIKTOK = "com.zhiliaoapp.musically";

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

function toMsg(r, p) {
  return {
    t: r.captured_at,
    s: typeof p.sender === "string" ? p.sender : "",
    d: typeof p.direction === "string" ? p.direction : "",
    x: typeof p.text === "string" ? p.text : "",
    src: typeof r.source === "string" && r.source ? r.source : "",
  };
}
function isMatch(text, sender, conv) {
  const n = NEEDLE;
  return text.toLowerCase().includes(n) || sender.toLowerCase().includes(n)
    || conv.toLowerCase().includes(n);
}

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const devices = {};
  for (const d of db.prepare("SELECT id, name FROM devices").all()) {
    devices[d.id] = d.name || d.id;
  }
  const kindCounts = db.prepare(
    "SELECT kind, COUNT(*) AS n FROM events GROUP BY kind ORDER BY n DESC"
  ).all();
  const rows = db.prepare(
    "SELECT id, device_id, kind, source, captured_at, received_at, payload, encrypted"
    + " FROM events WHERE kind = 'message' ORDER BY captured_at, id"
  ).all();

  const threads = {};
  const matchCount = {};
  const matchBySource = {};
  const threadSource = {};
  let scanned = 0, scannedTikTok = 0, fail = 0, unencrypted = 0;
  const scannedByDevice = {};
  for (const r of rows) {
    let p;
    try {
      p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
      if (!r.encrypted) unencrypted += 1;
    } catch (e) { fail += 1; continue; }
    if (!p || typeof p !== "object") continue;
    scanned += 1;
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    if (app !== TIKTOK) continue;
    scannedTikTok += 1;
    const devName = devices[r.device_id] || r.device_id;
    scannedByDevice[devName] = (scannedByDevice[devName] || 0) + 1;
    const text = typeof p.text === "string" ? p.text : "";
    const sender = typeof p.sender === "string" ? p.sender : "";
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const key = devName + "|" + app + "|" + (conv || sender || "Unknown");
    if (!threads[key]) {
      threads[key] = { device: devName, app, conversation: conv || sender || "Unknown", messages: [] };
      threadSource[key] = {};
    }
    threads[key].messages.push(toMsg(r, p));
    const src = typeof r.source === "string" && r.source ? r.source : "unknown";
    threadSource[key][src] = (threadSource[key][src] || 0) + 1;
    if (isMatch(text, sender, conv)) {
      matchCount[key] = (matchCount[key] || 0) + 1;
      matchBySource[src] = (matchBySource[src] || 0) + 1;
    }
  }

  const out = { source: "AWS live (/opt/andsv/andsv.db), TikTok only, Dec 12 2026",
    scanned_messages: scanned, scanned_tiktok_messages: scannedTikTok,
    scanned_tiktok_by_device: scannedByDevice,
    decrypt_failed: fail, unencrypted: unencrypted,
    kind_counts: kindCounts,
    conversations: [] };
  let totalMatches = 0, totalThreadMessages = 0;
  for (const key of Object.keys(threads).sort()) {
    const n = matchCount[key] || 0;
    if (!n) continue;
    const t = threads[key];
    t.messages.sort((a, b) => (a.t < b.t ? -1 : a.t > b.t ? 1 : 0));
    totalMatches += n;
    totalThreadMessages += t.messages.length;
    out.conversations.push({ device: t.device, app: t.app, conversation: t.conversation,
      matches: n, thread_messages: t.messages.length,
      by_source: threadSource[key],
      first_at: t.messages[0].t, last_at: t.messages[t.messages.length - 1].t,
      messages: t.messages });
  }
  out.matches_total = totalMatches;
  out.total_thread_messages = totalThreadMessages;
  out.matches_by_source = matchBySource;

  const b64 = zlib.gzipSync(Buffer.from(JSON.stringify(out), "utf8")).toString("base64");
  fs.writeFileSync(OUT_B64, b64);
  const summary = { conversations: out.conversations.map((c) => ({
      device: c.device, app: c.app, conversation: c.conversation,
      matches: c.matches, thread_messages: c.thread_messages,
      by_source: c.by_source, first_at: c.first_at, last_at: c.last_at })),
    matches_total: totalMatches, total_thread_messages: totalThreadMessages,
    matches_by_source: matchBySource,
    scanned_messages: scanned, scanned_tiktok_messages: scannedTikTok,
    scanned_tiktok_by_device: scannedByDevice,
    decrypt_failed: fail, unencrypted: unencrypted,
    kind_counts: kindCounts,
    b64_bytes: b64.length, slices: Math.ceil(b64.length / SLICE_CHARS),
    slice_chars: SLICE_CHARS };
  console.log("BUILD_RESULT " + JSON.stringify(summary));
} catch (e) {
  console.log("BUILD_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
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
