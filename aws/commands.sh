#!/usr/bin/env bash
# check 1798043792.3696713
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/q.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst rows = db.prepare(`SELECT d.id, d.name, d.paired_at, d.last_seen_at,\n (SELECT COUNT(*) FROM events e WHERE e.device_id=d.id) AS events,\n (SELECT MAX(received_at) FROM events e WHERE e.device_id=d.id) AS last_event\n FROM devices d WHERE d.name='SM-G960U1'`).all();\nfor (const r of rows) console.log(JSON.stringify(r));\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/q.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 30
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
