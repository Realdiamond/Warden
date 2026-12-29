#!/usr/bin/env bash
# restore max media 100 1798576836.367386
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/restoremax.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst fs = require('node:fs');\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst db = new DatabaseSync('/opt/andsv/andsv.db');\ndb.exec('PRAGMA busy_timeout = 30000');\nconst row = db.prepare('SELECT capture_settings, last_seen_at FROM devices WHERE id=?').get(DEV);\nif (!row) { console.log('ERR device not found'); process.exit(1); }\nconsole.log('LAST_SEEN', row.last_seen_at);\nconst before = JSON.parse(row.capture_settings);\nconst beforeStr = JSON.stringify(before);\nconsole.log('BEFORE version', before.version, 'flat maxMediaMb', before.maxMediaMb, 'media.maxMediaMb', before.media && before.media.maxMediaMb, 'readerApps', before.reader && before.reader.apps && before.reader.apps.length);\nif (before.version !== 8 || before.maxMediaMb !== 42 || !before.media || before.media.maxMediaMb !== 42) {\n  console.log('ERR unexpected current config, aborting without change'); process.exit(2);\n}\nconst bak = '/opt/andsv/capture-settings-backup-' + DEV.slice(0,8) + '-v8-' + Date.now() + '.json';\nfs.writeFileSync(bak, row.capture_settings);\nconsole.log('BACKUP', bak);\nconst after = JSON.parse(beforeStr);\nafter.maxMediaMb = 100;\nafter.media.maxMediaMb = 100;\nafter.version = 9;\nconst chk = JSON.parse(JSON.stringify(after));\nchk.maxMediaMb = before.maxMediaMb; chk.media.maxMediaMb = before.media.maxMediaMb; chk.version = before.version;\nif (JSON.stringify(chk) !== beforeStr) { console.log('ERR preservation check failed, aborting'); process.exit(1); }\nconsole.log('PRESERVATION_OK only version+maxMediaMb(flat+media) differ');\ndb.exec('BEGIN IMMEDIATE');\ntry {\n  db.prepare('UPDATE devices SET capture_settings=? WHERE id=?').run(JSON.stringify(after), DEV);\n  db.exec('COMMIT');\n} catch(e) { db.exec('ROLLBACK'); throw e; }\nconst rbRow = db.prepare('SELECT capture_settings, last_seen_at FROM devices WHERE id=?').get(DEV);\nconst rb = JSON.parse(rbRow.capture_settings);\nconsole.log('AFTER version', rb.version, 'flat maxMediaMb', rb.maxMediaMb, 'media.maxMediaMb', rb.media.maxMediaMb, 'readerApps', rb.reader.apps.length, 'last_seen', rbRow.last_seen_at);\nconsole.log('AFTER media', JSON.stringify(rb.media));\nconsole.log('AFTER hidden', JSON.stringify(rb.hiddenNotifications));\nconst chk2 = JSON.parse(JSON.stringify(rb));\nchk2.maxMediaMb = before.maxMediaMb; chk2.media.maxMediaMb = before.media.maxMediaMb; chk2.version = before.version;\nconsole.log('READBACK_PRESERVATION', JSON.stringify(chk2) === beforeStr ? 'OK' : 'MISMATCH');\nEOF", "timeout 60 /usr/local/bin/node --experimental-sqlite /tmp/restoremax.cjs; echo NODE_EXIT=$?"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "SSM_CMD $CMD_ID"
for i in $(seq 1 30); do
  sleep 10
  ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1)
  echo "poll $i $ST"
  if [ "$ST" != "InProgress" ] && [ "$ST" != "Pending" ] && [ "$ST" != "Delayed" ]; then break; fi
done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
