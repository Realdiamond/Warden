#!/usr/bin/env bash
# Check G AWS data: Dec 8-11 counts, latest captured/received
# run: 1797023411.572
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { DatabaseSync } = require("node:sqlite");
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
  const byDay = db.prepare(
    "SELECT substr(captured_at,1,10) AS day, COUNT(*) AS n FROM events"
    + " WHERE device_id = ? GROUP BY day ORDER BY day"
  ).all(G);
  const byDayKind = db.prepare(
    "SELECT substr(captured_at,1,10) AS day, kind, COUNT(*) AS n FROM events"
    + " WHERE device_id = ? AND substr(captured_at,1,10) >= '2026-12-08'"
    + " GROUP BY day, kind ORDER BY day, kind"
  ).all(G);
  const totals = db.prepare(
    "SELECT COUNT(*) AS total, MIN(captured_at) AS earliest_captured,"
    + " MAX(captured_at) AS latest_captured, MAX(received_at) AS latest_received"
    + " FROM events WHERE device_id = ?"
  ).get(G);
  const latest = db.prepare(
    "SELECT id, kind, captured_at, received_at FROM events WHERE device_id = ?"
    + " ORDER BY received_at DESC, id DESC LIMIT 5"
  ).all(G);
  const device = db.prepare(
    "SELECT id, name, last_seen_at, created_at FROM devices WHERE id = ?"
  ).get(G);
  const allTotals = db.prepare(
    "SELECT COUNT(*) AS total_events, COUNT(DISTINCT device_id) AS devices"
    + " FROM events"
  ).get();
  console.log("DEC9_CHECK " + JSON.stringify({
    device: device, totals: totals, by_day: byDay, by_day_kind_dec8plus: byDayKind,
    latest_5: latest, all_totals: allTotals,
  }));
} catch (e) {
  console.log("DEC9_CHECK " + JSON.stringify({ error: String((e && e.message) || e) }));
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
