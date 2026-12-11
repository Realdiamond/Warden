#!/usr/bin/env bash
# Odk live PDF: build full threads file on EC2
# run: 1797021601.409
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const zlib = require("node:zlib");
const { execFileSync } = require("node:child_process");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");

const URL = "https://muse.ai/files/1514224838438374/1093967980401672/es9o1knw085bqnlswixrhqlt/odk-live-new-events.json";
const NEW_FILE = "/tmp/odk-live-new-events.json";
const SQL_FILE = "/tmp/andsv-export-2026-12-11.sql";
const SCRATCH_DB = "/tmp/cf-export-threads2.db";
const OUT_B64 = "/tmp/odk-threads-full.b64";
const SLICE_CHARS = 18000;
const NEEDLE = "odk";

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
  console.log("BUILD_RESULT " + JSON.stringify({ error: "no Cloudflare key on EC2" }));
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

const DEVICES = {
  "a7d858f7-b9d1-4db3-9221-20d9269bcfe0": "SM-G960U1",
  "779bcaa6-89f0-4b1e-99c0-1d7b3c10141d": "SM-A065F",
  "be1f31ba-f135-4701-a700-5dae5768813e": "SM-S918W",
  "ed110378-f571-483f-bc07-d4f934e57571": "TECNO KC8",
  "8b380a42-50a6-4f7b-87da-f668036c6f63": "Smoke",
  "d65659bf-3118-44c4-a151-0fabee9814b0": "Big",
  "2fc1839a-64ab-4323-91d5-edd885f06f68": "Tyy",
};

function toMsg(r, p) {
  return {
    t: r.captured_at,
    s: typeof p.sender === "string" ? p.sender : "",
    d: typeof p.direction === "string" ? p.direction : "",
    x: typeof p.text === "string" ? p.text : "",
  };
}
function isMatch(text, sender, conv) {
  const n = NEEDLE;
  return text.toLowerCase().includes(n) || sender.toLowerCase().includes(n)
    || conv.toLowerCase().includes(n);
}

try {
  // 1. live delta file
  execFileSync("curl", ["-fsSL", URL, "-o", NEW_FILE], { stdio: "pipe" });
  const newRows = JSON.parse(fs.readFileSync(NEW_FILE, "utf8"));

  // 2. export scratch DB
  if (!fs.existsSync(SQL_FILE)) {
    console.log("BUILD_RESULT " + JSON.stringify({ error: "export SQL file not on EC2" }));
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
  const expRows = scratch.prepare(
    "SELECT id, device_id, kind, captured_at, received_at, payload, encrypted"
    + " FROM events WHERE kind = 'message' ORDER BY captured_at, id"
  ).all();
  scratch.close();
  try { fs.unlinkSync(SCRATCH_DB); } catch (_) {}

  // 3. decrypt everything, group by conversation, track matches
  const threads = {};
  const matchCount = {};
  const seen = new Set();
  let scannedExp = 0, scannedNew = 0, failExp = 0, failNew = 0;
  function add(r, devName, isNew) {
    if (seen.has(r.id)) return;
    seen.add(r.id);
    let p;
    try {
      p = r.encrypted ? decryptCf(r.payload) : JSON.parse(r.payload);
    } catch (e) { if (isNew) failNew++; else failExp++; return; }
    if (!p || typeof p !== "object") return;
    if (isNew) scannedNew++; else scannedExp++;
    const text = typeof p.text === "string" ? p.text : "";
    const sender = typeof p.sender === "string" ? p.sender : "";
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    const key = devName + "|" + app + "|" + (conv || sender || "Unknown");
    if (!threads[key]) {
      threads[key] = { device: devName, app, conversation: conv || sender || "Unknown", messages: [] };
    }
    threads[key].messages.push(toMsg(r, p));
    if (isMatch(text, sender, conv)) matchCount[key] = (matchCount[key] || 0) + 1;
  }
  for (const r of expRows) add(r, devices[r.device_id] || r.device_id, false);
  for (const r of newRows) add(r, DEVICES[r.device_id] || r.device_id, true);

  // 4. keep only matching conversations, sort messages oldest first
  const out = { source: "live Cloudflare D1: Dec 11 07:01 WAT export + live delta (received after 2026-12-11T06:01:00Z)",
    scanned_export: scannedExp, scanned_new: scannedNew,
    decrypt_failed_export: failExp, decrypt_failed_new: failNew,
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
      first_at: t.messages[0].t, last_at: t.messages[t.messages.length - 1].t,
      messages: t.messages });
  }
  out.matches_total = totalMatches;
  out.total_thread_messages = totalThreadMessages;

  const b64 = zlib.gzipSync(Buffer.from(JSON.stringify(out), "utf8")).toString("base64");
  fs.writeFileSync(OUT_B64, b64);
  const summary = { conversations: out.conversations.map((c) => ({
      device: c.device, app: c.app, conversation: c.conversation,
      matches: c.matches, thread_messages: c.thread_messages,
      first_at: c.first_at, last_at: c.last_at })),
    matches_total: totalMatches, total_thread_messages: totalThreadMessages,
    scanned_export: scannedExp, scanned_new: scannedNew,
    decrypt_failed_export: failExp, decrypt_failed_new: failNew,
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
