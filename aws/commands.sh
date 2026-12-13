#!/usr/bin/env bash
# G evening window check
# run: 1797194920.991
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require('node:fs');
const { DatabaseSync } = require('node:sqlite');
const { createDecipheriv } = require('node:crypto');
function loadEnv(p) {
  const out = {};
  for (const line of fs.readFileSync(p, 'utf8').split('\n')) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) out[m[1]] = m[2].trim();
  }
  return out;
}
const env = loadEnv('/etc/andsv.env');
const KEY = Buffer.from(env.ANDSV_ENCRYPTION_KEY, 'hex');
const KEY_CF = env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;
function tryDecryptWithKey(blob, key) {
  const parts = blob.split('.');
  if (parts.length === 3) {
    const d = createDecipheriv('aes-256-gcm', key, Buffer.from(parts[0], 'base64'));
    d.setAuthTag(Buffer.from(parts[1], 'base64'));
    return JSON.parse(Buffer.concat([d.update(Buffer.from(parts[2], 'base64')), d.final()]).toString('utf8'));
  }
  if (parts.length === 2) {
    const ct = Buffer.from(parts[1], 'base64');
    const d = createDecipheriv('aes-256-gcm', key, Buffer.from(parts[0], 'base64'));
    d.setAuthTag(ct.subarray(ct.length - 16));
    return JSON.parse(Buffer.concat([d.update(ct.subarray(0, ct.length - 16)), d.final()]).toString('utf8'));
  }
  throw new Error('malformed ciphertext');
}
function decryptJson(blob) {
  try { return tryDecryptWithKey(blob, KEY); }
  catch (e) {
    if (KEY_CF && e.message !== 'malformed ciphertext') return tryDecryptWithKey(blob, KEY_CF);
    throw e;
  }
}
const G = '7f98f21c-a5bc-428d-b83a-99849549d4b3';
const FROM = '2026-12-13T19:20:00'; // 8:20 PM WAT
const TO = '2026-12-13T20:08:00';   // just past 9:07 PM WAT
try {
  const db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });
  db.exec('PRAGMA busy_timeout = 60000;');
  const kinds = db.prepare(
    "SELECT kind, source, COUNT(*) AS n, MIN(received_at) AS first_received, MAX(received_at) AS last_received " +
    "FROM events WHERE device_id = ? AND received_at >= ? AND received_at < ? GROUP BY kind, source ORDER BY n DESC"
  ).all(G, FROM, TO);
  const rows = db.prepare(
    "SELECT kind, source, captured_at, received_at, payload, encrypted FROM events " +
    "WHERE device_id = ? AND kind = 'message' AND received_at >= ? AND received_at < ? ORDER BY received_at ASC"
  ).all(G, FROM, TO);
  const byAppSource = {};
  for (const r of rows) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) { continue; }
    const app = (p && typeof p.app === 'string') ? p.app : '(none)';
    const key = r.source + ' | ' + app;
    if (!byAppSource[key]) byAppSource[key] = { n: 0, first_captured: r.captured_at, last_captured: r.captured_at };
    byAppSource[key].n++;
    byAppSource[key].last_captured = r.captured_at;
  }
  const statusRows = db.prepare(
    "SELECT captured_at, received_at, payload, encrypted FROM events " +
    "WHERE device_id = ? AND kind = 'status' AND received_at >= ? AND received_at < ? ORDER BY received_at ASC"
  ).all(G, FROM, TO);
  const statuses = statusRows.map(r => {
    let p = null;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) {}
    return { received_at: r.received_at, outbox: p && p.outboxCount, mirror_outbox: p && p.mirrorOutboxCount,
      diag_tail: p && p.permissions && Array.isArray(p.permissions.diag) ? p.permissions.diag.slice(-4) : [] };
  });
  console.log(JSON.stringify({ kinds, messages_by_app: byAppSource, statuses }));
} catch (e) {
  console.log('ERROR: ' + e.message);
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
