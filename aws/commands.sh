#!/usr/bin/env bash
# counts 1798124296.6740603
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/q.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst rows = db.prepare(`SELECT kind, source, COUNT(*) AS n FROM events\n WHERE device_id='7f98f21c-a5bc-428d-b83a-99849549d4b3' GROUP BY kind, source ORDER BY n DESC`).all();\nfor (const r of rows) console.log(JSON.stringify(r));\nconst d = db.prepare(\"SELECT last_seen_at FROM devices WHERE id='7f98f21c-a5bc-428d-b83a-99849549d4b3'\").get();\nconsole.log(JSON.stringify(d));\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/q.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 30
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
