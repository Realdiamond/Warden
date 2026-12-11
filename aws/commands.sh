#!/usr/bin/env bash
# read G backup counts
# run: 1796985555.921
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { DatabaseSync } = require("node:sqlite");
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const CUTOFF = "2026-12-08T00:00:00.000Z";
const total = db.prepare("SELECT COUNT(*) AS n FROM events WHERE device_id = ? AND captured_at < ?").get(G, CUTOFF);
const byKind = db.prepare("SELECT kind, COUNT(*) AS count FROM events WHERE device_id = ? AND captured_at < ? GROUP BY kind ORDER BY count DESC").all(G, CUTOFF);
const byDay = db.prepare("SELECT substr(captured_at,1,10) AS day, COUNT(*) AS count FROM events WHERE device_id = ? AND captured_at < ? GROUP BY day ORDER BY day DESC").all(G, CUTOFF);
const totalAll = db.prepare("SELECT COUNT(*) AS n FROM events WHERE device_id = ?").get(G);
console.log("CLD_COUNTS " + JSON.stringify({ backupTotal: total.n, totalAll: totalAll.n, byKind, byDay }));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
