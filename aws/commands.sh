#!/usr/bin/env bash
# cfgv8 1798574100.4083793
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/cfgv8.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst fs = require('fs');\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst cols = db.prepare(\"PRAGMA table_info(devices)\").all().map(c=>c.name);\nconsole.log('COLS', cols.join(','));\nconst row = db.prepare('SELECT capture_settings, blocked_apps, last_seen_at FROM devices WHERE id=?').get(DEV);\nconst cur = JSON.parse(row.capture_settings);\nconsole.log('CURRENT_VERSION', cur.version);\nconsole.log('CURRENT_JSON', JSON.stringify(cur));\ntry {\n  const bak = JSON.parse(fs.readFileSync('/opt/andsv/capture-settings-backup-7f98f21c-1798565890354.json','utf8'));\n  const b = bak.captureSettings || bak.config || bak;\n  console.log('BACKUP_VERSION', b.version);\n  console.log('BACKUP_JSON', JSON.stringify(b));\n} catch(e){ console.log('BACKUP_ERR', String(e).slice(0,200)); }\nconsole.log('BACKUP_FILES', fs.readdirSync('/opt/andsv').filter(f=>f.includes('capture-settings')||f.includes('backup')).join(' | '));\nconst st = db.prepare(\"SELECT captured_at, received_at FROM events WHERE device_id=? AND kind='status' ORDER BY captured_at DESC LIMIT 3\").all(DEV);\nconsole.log('STATUS_TIMES', JSON.stringify(st));\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/cfgv8.cjs", "journalctl -u andsv-api --since '2026-12-29 16:00:00 UTC' --until '2026-12-29 20:30:00 UTC' --no-pager 2>/dev/null | grep -E 'method.:.PUT' | grep -vE 'watch-terms' | head -40", "ls -la --time-style=full-iso /opt/andsv/andsv.db* /opt/andsv/capture-settings-backup-7f98f21c-1798565890354.json 2>/dev/null"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --region eu-north-1 --query 'StandardOutputContent' --output text
