#!/usr/bin/env bash
# Copy G to AWS: add content_key column + index on AWS events
# run: 1796949868.627
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { DatabaseSync } = require("node:sqlite");
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
db.exec("PRAGMA foreign_keys = ON;");

const cols = db.prepare("SELECT name FROM pragma_table_info('events')")
  .all().map(c => c.name);
let added = false;
if (!cols.includes("content_key")) {
  db.exec("ALTER TABLE events ADD COLUMN content_key TEXT");
  added = true;
}
db.exec("CREATE INDEX IF NOT EXISTS idx_events_content_key"
  + " ON events(device_id, content_key) WHERE content_key IS NOT NULL");
console.log("SCHEMA_RESULT " + JSON.stringify({content_key_added: added}));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
