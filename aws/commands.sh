#!/usr/bin/env bash
# wa-last 1798127766.642157
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/q.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst q = db.prepare(`SELECT source, app, COUNT(*) AS n,\n  MAX(captured_at) AS last_captured, MAX(received_at) AS last_received\n  FROM events WHERE device_id='7f98f21c-a5bc-428d-b83a-99849549d4b3'\n  AND kind='message' AND app IN ('com.whatsapp','whatsapp','com.whatsapp.w4b')\n  GROUP BY source, app ORDER BY source, app`);\nfor (const r of q.all()) console.log(JSON.stringify(r));\nconst d = db.prepare(\"SELECT last_seen_at FROM devices WHERE id='7f98f21c-a5bc-428d-b83a-99849549d4b3'\").get();\nconsole.log(JSON.stringify(d));\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/q.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 30
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
