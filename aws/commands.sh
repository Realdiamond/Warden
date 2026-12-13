#!/usr/bin/env bash
# Messenger orca count for G on AWS
# run: 1797144835.952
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
const KEY_CF = env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex") : null;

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

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
  const totals = db.prepare(
    "SELECT COUNT(*) AS total, MIN(captured_at) AS earliest, MAX(captured_at) AS latest_captured, MAX(received_at) AS latest_received FROM events WHERE device_id = ?"
  ).get(G);
  const bySourceDay = db.prepare(
    "SELECT substr(captured_at,1,10) AS day, kind, source, COUNT(*) AS n FROM events WHERE device_id = ? AND kind IN ('message','call') GROUP BY day, kind, source ORDER BY day, kind, source"
  ).all(G);
  const bySource = db.prepare(
    "SELECT kind, source, COUNT(*) AS n FROM events WHERE device_id = ? AND kind IN ('message','call') GROUP BY kind, source"
  ).all(G);
  // Decrypt scan over message+call rows: count com.facebook.orca by kind/source/day.
  const rows = db.prepare(
    "SELECT captured_at, kind, source, payload, encrypted FROM events WHERE device_id = ? AND kind IN ('message','call')"
  ).all(G);
  const orca = { chat: 0, notification: 0, call: 0, other: 0 };
  const orcaByDay = {};
  const orcaChatCaps = [];
  const orcaNotifCaps = [];
  const orcaChatConvs = {};
  let scanned = 0, fail = 0, plain = 0;
  for (const r of rows) {
    let p;
    try {
      p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
    } catch (e) { fail++; continue; }
    if (!r.encrypted) plain++;
    scanned++;
    const app = p && typeof p.app === "string" ? p.app : "";
    if (app !== "com.facebook.orca") continue;
    const day = (r.captured_at || "").slice(0, 10);
    const key = r.kind + "/" + (r.source || "");
    orcaByDay[day + "|" + key] = (orcaByDay[day + "|" + key] || 0) + 1;
    if (r.kind === "message" && r.source === "chat") {
      orca.chat++;
      const conv = (p && typeof p.conversation === "string" ? p.conversation : "") || "(no conv)";
      orcaChatConvs[conv] = (orcaChatConvs[conv] || 0) + 1;
      if (orcaChatCaps.length < 5) orcaChatCaps.push(r.captured_at);
    } else if (r.kind === "message" && r.source === "notification") {
      orca.notification++;
      if (orcaNotifCaps.length < 5) orcaNotifCaps.push(r.captured_at);
    } else if (r.kind === "call") {
      orca.call++;
    } else {
      orca.other++;
    }
  }
  console.log("AWS_MESSENGER_CHECK " + JSON.stringify({
    totals, bySource, bySourceDay,
    scanned, decrypt_failed: fail, plaintext: plain,
    orca, orcaByDay, orcaChatCaps, orcaNotifCaps, orcaChatConvs
  }));
} catch (e) {
  console.log("AWS_MESSENGER_CHECK " + JSON.stringify({ error: String((e && e.message) || e) }));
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
