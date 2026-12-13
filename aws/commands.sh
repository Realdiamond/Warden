#!/usr/bin/env bash
# Messenger usage diagnosis
# run: 1797186184.843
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
try {
  const db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });
  db.exec('PRAGMA busy_timeout = 60000;');
  // app_usage today: find Messenger foreground sessions
  const usage = db.prepare(
    "SELECT captured_at, received_at, payload, encrypted FROM events " +
    "WHERE device_id = ? AND kind = 'app_usage' AND received_at >= '2026-12-13T00:00:00' ORDER BY captured_at ASC"
  ).all(G);
  const orcaUsage = [];
  const usageApps = {};
  for (const r of usage) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) { continue; }
    const app = (p && (p.app || p.package || p.packageName)) || '(none)';
    usageApps[app] = (usageApps[app] || 0) + 1;
    if (typeof app === 'string' && app.includes('orca')) {
      orcaUsage.push({ captured_at: r.captured_at, p });
    }
  }
  // latest status event, full payload keys
  const status = db.prepare(
    "SELECT captured_at, received_at, payload, encrypted FROM events " +
    "WHERE device_id = ? AND kind = 'status' ORDER BY received_at DESC LIMIT 1"
  ).get(G);
  let statusPayload = null;
  if (status) {
    try { statusPayload = status.encrypted ? decryptJson(status.payload) : JSON.parse(status.payload); } catch (e) { statusPayload = 'decrypt failed'; }
  }
  console.log(JSON.stringify({
    usage_apps_today: usageApps,
    orca_usage_count: orcaUsage.length,
    orca_usage_first: orcaUsage[0] || null,
    orca_usage_last: orcaUsage[orcaUsage.length - 1] || null,
    orca_usage_sample: orcaUsage.slice(-3),
    latest_status: status ? { captured_at: status.captured_at, received_at: status.received_at, payload: statusPayload } : null
  }));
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
