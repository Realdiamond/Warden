#!/usr/bin/env bash
# G last data check
# run: 1797194815.362
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

try {
  const { DatabaseSync } = require('node:sqlite');
  const db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });
  db.exec('PRAGMA busy_timeout = 60000;');
  const G = '7f98f21c-a5bc-428d-b83a-99849549d4b3';
  const overall = db.prepare(
    "SELECT COUNT(*) AS total, MAX(received_at) AS last_received, MAX(captured_at) AS last_captured " +
    "FROM events WHERE device_id = ?"
  ).get(G);
  const byKind = db.prepare(
    "SELECT kind, source, COUNT(*) AS n_today, MAX(received_at) AS last_received FROM events " +
    "WHERE device_id = ? AND received_at >= '2026-12-13T00:00:00' GROUP BY kind, source ORDER BY last_received DESC"
  ).all(G);
  console.log(JSON.stringify({ now_utc: new Date().toISOString(), overall, by_kind_today: byKind }));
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
