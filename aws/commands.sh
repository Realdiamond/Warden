#!/usr/bin/env bash
# Check G AWS data: Dec 3-9 per-day chat/notification/call counts, latest chat
# run: 1797096247.456
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { DatabaseSync } = require("node:sqlite");
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
  const byDay = db.prepare(
    "SELECT substr(captured_at,1,10) AS day, kind, source, COUNT(*) AS n FROM events"
    + " WHERE device_id = ? AND captured_at >= '2026-12-03' AND captured_at < '2026-12-10'"
    + " GROUP BY day, kind, source ORDER BY day, kind, source"
  ).all(G);
  const totals = db.prepare(
    "SELECT COUNT(*) AS total, MIN(captured_at) AS earliest_captured,"
    + " MAX(captured_at) AS latest_captured, MAX(received_at) AS latest_received"
    + " FROM events WHERE device_id = ?"
  ).get(G);
  const latestChat = db.prepare(
    "SELECT kind, source, captured_at, received_at FROM events WHERE device_id = ?"
    + " AND kind = 'message' AND source = 'chat' ORDER BY received_at DESC, id DESC LIMIT 3"
  ).all(G);
  const latestChatCaptured = db.prepare(
    "SELECT MAX(captured_at) AS m FROM events WHERE device_id = ?"
    + " AND kind = 'message' AND source = 'chat'"
  ).get(G);
  const latest20 = db.prepare(
    "SELECT kind, source, captured_at, received_at FROM events WHERE device_id = ?"
    + " ORDER BY received_at DESC, id DESC LIMIT 20"
  ).all(G);
  console.log("AWS_DEC789_CHECK " + JSON.stringify({
    by_day_dec3_9: byDay, totals: totals, latest_chat_3: latestChat,
    latest_chat_captured: latestChatCaptured, latest_20: latest20,
  }));
} catch (e) {
  console.log("AWS_DEC789_CHECK " + JSON.stringify({ error: String((e && e.message) || e) }));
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
