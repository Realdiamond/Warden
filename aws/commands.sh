#!/usr/bin/env bash
# Copy G to AWS: count G events on AWS
# run: 1796985770.219
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { DatabaseSync } = require("node:sqlite");
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
db.exec("PRAGMA foreign_keys = ON;");

const row = db.prepare(
  "SELECT COUNT(*) AS c FROM events WHERE device_id = ?"
).get("7f98f21c-a5bc-428d-b83a-99849549d4b3");
console.log("COUNT_RESULT " + JSON.stringify({count: row.c}));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
