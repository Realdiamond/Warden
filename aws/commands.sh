#!/usr/bin/env bash
# idx 1798124367.7716951
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/q.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nfor (const r of db.prepare(\"SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='events'\").all())\n  console.log('index:', r.name);\nconst plan = db.prepare(`EXPLAIN QUERY PLAN SELECT id FROM events\n WHERE device_id=? AND (received_at > ? OR (received_at = ? AND id > ?))\n ORDER BY received_at ASC, id ASC LIMIT 500`).all('7f98f21c-a5bc-428d-b83a-99849549d4b3','2026-12-20','2026-12-20','');\nfor (const r of plan) console.log('plan:', r.detail);\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/q.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 30
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
