#!/usr/bin/env bash
# Messenger PDF: build full export on AWS
# run: 1797156044.195
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const zlib = require("node:zlib");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");

const OUT_B64 = "/tmp/messenger-full.b64";
const SLICE_CHARS = 18000;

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
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(ct.subarray(ct.length - 16));
    return JSON.parse(Buffer.concat([d.update(ct.subarray(0, ct.length - 16)), d.final()]).toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function decryptJson(blob) {
  try { return tryDecryptWithKey(blob, KEY); }
  catch (e) {
    if (KEY_CF && e.message !== "malformed ciphertext") return tryDecryptWithKey(blob, KEY_CF);
    throw e;
  }
}

const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const ORCA = "com.facebook.orca";

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const rows = db.prepare(
    "SELECT id, kind, source, captured_at, received_at, payload, encrypted"
    + " FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat'"
    + " ORDER BY captured_at ASC, id ASC"
  ).all(G);
  let decryptFailed = 0, scanned = 0;
  const messages = [];
  const convCounts = {};
  for (const r of rows) {
    let p;
    try {
      p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
    } catch (e) { decryptFailed++; continue; }
    scanned++;
    if (!p || p.app !== ORCA) continue;
    const conv = typeof p.conversation === "string" && p.conversation ? p.conversation : "Unknown";
    messages.push({
      t: r.captured_at || "",
      c: conv,
      s: typeof p.sender === "string" ? p.sender : "",
      d: typeof p.direction === "string" ? p.direction : "",
      x: typeof p.text === "string" ? p.text : "",
    });
    convCounts[conv] = (convCounts[conv] || 0) + 1;
  }
  const data = {
    device: "SM-G960U1",
    device_id: G,
    app: ORCA,
    source: "chat",
    exported_at: new Date().toISOString(),
    messages: messages,
    conversations: Object.entries(convCounts)
      .map(([name, count]) => ({ name, count }))
      .sort((a, b) => b.count - a.count),
  };
  const raw = Buffer.from(JSON.stringify(data), "utf8");
  const b64 = zlib.gzipSync(raw).toString("base64");
  fs.writeFileSync(OUT_B64, b64);
  console.log("BUILD_RESULT " + JSON.stringify({
    scanned_chat: scanned,
    decrypt_failed: decryptFailed,
    messenger_messages: messages.length,
    conversations: data.conversations.length,
    first_at: messages.length ? messages[0].t : null,
    last_at: messages.length ? messages[messages.length - 1].t : null,
    json_bytes: raw.length,
    b64_bytes: b64.length,
    slices: Math.ceil(b64.length / SLICE_CHARS),
    slice_chars: SLICE_CHARS,
  }));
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
