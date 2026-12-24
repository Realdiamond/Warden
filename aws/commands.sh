#!/usr/bin/env bash
# Backup and add app column 1798124833.2297335
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["ls -la /opt/andsv | head -20; df -h /opt/andsv | tail -1; systemctl is-active andsv-api; /usr/local/bin/node --version; ls -la /opt/andsv/services/api/src/routes/ 2>/dev/null || find /opt/andsv -maxdepth 3 -name events.ts 2>/dev/null", "cat > /tmp/step1.cjs << 'EOF2'\nconst { DatabaseSync } = require('node:sqlite');\nconst fs = require('fs');\nconst db = new DatabaseSync('/opt/andsv/andsv.db');\ndb.exec('PRAGMA busy_timeout = 30000');\nconst total = db.prepare('SELECT COUNT(*) AS n FROM events').get().n;\nconsole.log('total events before:', total);\nfor (const r of db.prepare(\"SELECT kind, source, COUNT(*) AS n FROM events WHERE device_id='7f98f21c-a5bc-428d-b83a-99849549d4b3' GROUP BY kind, source ORDER BY n DESC\").all()) console.log('G', r.kind, r.source, r.n);\nconst cols = db.prepare(\"PRAGMA table_info(events)\").all().map(c=>c.name);\nconsole.log('columns:', cols.join(','));\nconst backup = '/opt/andsv/andsv-backup-appfilter-20261224.db';\nif (!fs.existsSync(backup)) { db.exec(\"VACUUM INTO '\" + backup + \"'\"); console.log('backup written'); } else console.log('backup already exists');\nconsole.log('backup bytes:', fs.statSync(backup).size, 'db bytes:', fs.statSync('/opt/andsv/andsv.db').size);\nif (!cols.includes('app')) { db.exec('ALTER TABLE events ADD COLUMN app TEXT'); console.log('app column added'); } else console.log('app column already present');\nconsole.log('total events after:', db.prepare('SELECT COUNT(*) AS n FROM events').get().n);\nEOF2", "/usr/local/bin/node --experimental-sqlite /tmp/step1.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
for i in $(seq 1 20); do
  sleep 15
  ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1)
  if [ "$ST" != "InProgress" ] && [ "$ST" != "Pending" ] && [ "$ST" != "Delayed" ]; then break; fi
done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
