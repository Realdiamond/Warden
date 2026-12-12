#!/usr/bin/env bash
# AWS TikTok Odk: probe TikTok rows by source (chat vs notification)
# run: 1797059963.388
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");
function loadEnv(p){const o={};for(const l of fs.readFileSync(p,"utf8").split("\n")){const m=l.match(/^([A-Z0-9_]+)=(.*)$/);if(m)o[m[1]]=m[2].trim();}return o;}
const env = loadEnv("/etc/andsv.env");
const KEY = Buffer.from(env.ANDSV_ENCRYPTION_KEY, "hex");
const KEY_CF = env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex") : null;
function tryK(blob, key){
  const parts = blob.split(".");
  if (parts.length === 3) {
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(Buffer.from(parts[1], "base64"));
    return JSON.parse(Buffer.concat([d.update(Buffer.from(parts[2], "base64")), d.final()]).toString("utf8"));
  }
  if (parts.length === 2) {
    const ct = Buffer.from(parts[1], "base64");
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(ct.subarray(ct.length-16));
    return JSON.parse(Buffer.concat([d.update(ct.subarray(0, ct.length-16)), d.final()]).toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function dec(blob){
  try { return tryK(blob, KEY); }
  catch(e){ if(KEY_CF && e.message!=="malformed ciphertext") return tryK(blob, KEY_CF); throw e; }
}
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const bySourceAll = db.prepare("SELECT source, COUNT(*) AS n FROM events WHERE kind='message' GROUP BY source").all();
  const rows = db.prepare("SELECT source, payload, encrypted FROM events WHERE kind='message'").all();
  const tikBySource = {}; let tikTotal = 0, tikNotif = 0, fail = 0;
  for (const r of rows) {
    let p; try { p = r.encrypted ? dec(r.payload) : JSON.parse(r.payload); } catch(e){ fail++; continue; }
    if (!p || typeof p !== "object") continue;
    const app = typeof p.app === "string" ? p.app : "";
    if (app !== "com.zhiliaoapp.musically") continue;
    tikTotal++;
    const s = r.source || "unknown";
    tikBySource[s] = (tikBySource[s] || 0) + 1;
    if (s === "notification") tikNotif++;
  }
  console.log("PROBE_RESULT " + JSON.stringify({ by_source_all_messages: bySourceAll, tiktok_total: tikTotal, tiktok_by_source: tikBySource, tiktok_notification_rows: tikNotif, decrypt_failed: fail }));
} catch(e){ console.log("PROBE_RESULT " + JSON.stringify({ error: String(e.message||e) })); process.exit(1); }

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
