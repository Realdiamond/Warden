#!/usr/bin/env bash
# testdev 1798379219.444021
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/testdev.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst devs = db.prepare(`SELECT id, name, model, app_version, last_seen_at FROM devices ORDER BY last_seen_at DESC`).all();\nfor (const d of devs) console.log('DEV', JSON.stringify(d));\nconst t = devs.find(d => (d.model||'').includes('S918') || (d.name||'').includes('S918'));\nif (t) {\n  const tot = db.prepare(`SELECT COUNT(*) c, MAX(captured_at) lc, MAX(received_at) lr FROM events WHERE device_id=?`).get(t.id);\n  console.log('TOTAL', tot.c, 'lastCap', tot.lc, 'lastRec', tot.lr);\n  const kinds = db.prepare(`SELECT kind, source, COUNT(*) c, MAX(received_at) lr FROM events WHERE device_id=?\n    GROUP BY kind, source ORDER BY c DESC`).all(t.id);\n  for (const r of kinds) console.log('KIND', r.kind, r.source, r.c, 'lastRec', r.lr);\n  const recent = db.prepare(`SELECT substr(received_at,1,16) min, COUNT(*) c FROM events WHERE device_id=?\n    AND received_at >= datetime('now','-30 minutes') GROUP BY min ORDER BY min`).all(t.id);\n  for (const r of recent) console.log('REC_MIN', r.min, r.c);\n}\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/testdev.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 60
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
