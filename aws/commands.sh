#!/usr/bin/env bash
# Messenger orca Dec 13 latest for G on AWS
# run: 1797146365.208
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
    "SELECT COUNT(*) AS total, MAX(captured_at) AS latest_captured, MAX(received_at) AS latest_received FROM events WHERE device_id = ?"
  ).get(G);
  // Rows captured or received Dec 12-13: decrypt-scan for orca.
  const rows = db.prepare(
    "SELECT captured_at, received_at, kind, source, payload, encrypted FROM events WHERE device_id = ? AND kind IN ('message','call') AND (substr(captured_at,1,10) IN ('2026-12-12','2026-12-13') OR substr(received_at,1,10) IN ('2026-12-12','2026-12-13'))"
  ).all(G);
  const orca = { chatDec13Cap: 0, chatDec13Recv: 0, notifDec13Cap: 0, notifDec13Recv: 0, chatDec12: 0, notifDec12: 0, callDec13: 0 };
  const latest = { chatCap: null, chatRecv: null, notifCap: null, notifRecv: null, anyCap: null, anyRecv: null };
  const latestRows = { chatCap: null, chatRecv: null, notifCap: null, notifRecv: null, anyCap: null, anyRecv: null };
  let scanned = 0, fail = 0;
  function track(key, r, p) {
    if (!latest[key] || (r.captured_at || "") > latest[key]) {
      latest[key] = r.captured_at;
      latestRows[key] = { captured_at: r.captured_at, received_at: r.received_at, kind: r.kind, source: r.source, conversation: (p && p.conversation) || "", sender: (p && p.sender) || "" };
    }
  }
  function trackRecv(key, r, p) {
    if (!latest[key] || (r.received_at || "") > latest[key]) {
      latest[key] = r.received_at;
      latestRows[key] = { captured_at: r.captured_at, received_at: r.received_at, kind: r.kind, source: r.source, conversation: (p && p.conversation) || "", sender: (p && p.sender) || "" };
    }
  }
  for (const r of rows) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); }
    catch (e) { fail++; continue; }
    scanned++;
    if (!p || p.app !== "com.facebook.orca") continue;
    const capDay = (r.captured_at || "").slice(0, 10);
    const recvDay = (r.received_at || "").slice(0, 10);
    if (r.kind === "message" && r.source === "chat") {
      if (capDay === "2026-12-13") { orca.chatDec13Cap++; track("chatCap", r, p); }
      if (recvDay === "2026-12-13") { orca.chatDec13Recv++; trackRecv("chatRecv", r, p); }
      if (capDay === "2026-12-12") orca.chatDec12++;
      track("anyCap", r, p); trackRecv("anyRecv", r, p);
    } else if (r.kind === "message" && r.source === "notification") {
      if (capDay === "2026-12-13") { orca.notifDec13Cap++; track("notifCap", r, p); }
      if (recvDay === "2026-12-13") { orca.notifDec13Recv++; trackRecv("notifRecv", r, p); }
      if (capDay === "2026-12-12") orca.notifDec12++;
      track("anyCap", r, p); trackRecv("anyRecv", r, p);
    } else if (r.kind === "call") {
      if (capDay === "2026-12-13" || recvDay === "2026-12-13") orca.callDec13++;
      track("anyCap", r, p); trackRecv("anyRecv", r, p);
    }
  }
  console.log("AWS_MESSENGER_DEC13 " + JSON.stringify({
    totals, rowsDec12_13: rows.length, scanned, decrypt_failed: fail,
    orca, latest, latestRows
  }));
} catch (e) {
  console.log("AWS_MESSENGER_DEC13 " + JSON.stringify({ error: String((e && e.message) || e) }));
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
