#!/usr/bin/env bash
# g-offline-check 1798149596.5877483
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/q.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst dev='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst since='2026-12-24T19:13:15.949Z';\nconst r = db.prepare(`SELECT COUNT(*) AS n_new, MIN(received_at) AS first_new_received, MAX(received_at) AS last_received, MAX(captured_at) AS last_captured FROM events WHERE device_id=? AND received_at > ?`).get(dev, since);\nconsole.log(JSON.stringify(r));\nconst d = db.prepare(\"SELECT last_seen_at FROM devices WHERE id=?\").get(dev);\nconsole.log(JSON.stringify(d));\nconst any = db.prepare(`SELECT kind, COUNT(*) AS n, MAX(received_at) AS last_received FROM events WHERE device_id=? AND received_at > ? GROUP BY kind ORDER BY last_received DESC LIMIT 10`).all(dev, since);\nfor (const x of any) console.log(JSON.stringify(x));\nconst loc = db.prepare(`SELECT COUNT(*) AS n, MAX(captured_at) AS last_captured, MAX(received_at) AS last_received FROM events WHERE device_id=? AND kind='location'`).get(dev);\nconsole.log(JSON.stringify({location:loc}));\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/q.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 25
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
