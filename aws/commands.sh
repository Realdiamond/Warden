#!/usr/bin/env bash
# Messenger usage trend
# run: 1797186239.148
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
  const usage = db.prepare(
    "SELECT captured_at, payload, encrypted FROM events " +
    "WHERE device_id = ? AND kind = 'app_usage' AND received_at >= '2026-12-13T00:00:00' ORDER BY captured_at ASC"
  ).all(G);
  const series = {};
  for (const r of usage) {
    let p;
    try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); } catch (e) { continue; }
    const app = p && p.packageName;
    if (!app) continue;
    if (!series[app]) series[app] = [];
    series[app].push({ t: r.captured_at, ms: p.foregroundMs });
  }
  const summary = {};
  for (const app of Object.keys(series)) {
    const s = series[app];
    const first = s[0], last = s[s.length - 1];
    summary[app] = { snapshots: s.length, first_ms: first.ms, last_ms: last.ms,
      gained_ms_today: last.ms - first.ms, last_snapshot: last.t };
  }
  // when did orca foreground time change?
  const orcaChanges = [];
  const orca = series['com.facebook.orca'] || [];
  for (let i = 1; i < orca.length; i++) {
    if (orca[i].ms !== orca[i-1].ms) orcaChanges.push({ t: orca[i].t, from: orca[i-1].ms, to: orca[i].ms });
  }
  const liteChanges = [];
  const lite = series['com.facebook.lite'] || [];
  for (let i = 1; i < lite.length; i++) {
    if (lite[i].ms !== lite[i-1].ms) liteChanges.push({ t: lite[i].t, from: lite[i-1].ms, to: lite[i].ms });
  }
  console.log(JSON.stringify({
    orca: summary['com.facebook.orca'], orca_changes: orcaChanges,
    lite: summary['com.facebook.lite'], lite_changes: liteChanges.slice(-10),
    whatsapp: summary['com.whatsapp'], tiktok: summary['com.zhiliaoapp.musically']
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
