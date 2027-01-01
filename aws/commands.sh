#!/usr/bin/env bash
# sms5 verify 1798814360.5512831
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/sms5v.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst { createDecipheriv } = require('node:crypto');\nconst KEY = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY, 'hex');\nconst KEYCF = process.env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(process.env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;\nfunction dec(blob, key){ const p = blob.split('.');\n  if (p.length===3){ const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64')); d.setAuthTag(Buffer.from(p[1],'base64'));\n    return JSON.parse(Buffer.concat([d.update(Buffer.from(p[2],'base64')),d.final()]).toString('utf8')); }\n  const ct=Buffer.from(p[1],'base64'); const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64'));\n  d.setAuthTag(ct.subarray(ct.length-16));\n  return JSON.parse(Buffer.concat([d.update(ct.subarray(0,ct.length-16)),d.final()]).toString('utf8')); }\nfunction payload(r){ if(!r.encrypted) return JSON.parse(r.payload);\n  try{ return dec(r.payload, KEY); }catch(e){ return dec(r.payload, KEYCF); } }\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\ndb.exec('PRAGMA busy_timeout = 30000');\nconst dev = db.prepare('SELECT capture_settings, last_seen_at FROM devices WHERE id=?').get(DEV);\nconst cfg = JSON.parse(dev.capture_settings);\nconsole.log('SERVER version', cfg.version, 'sms', JSON.stringify(cfg.sms), 'last_seen', dev.last_seen_at);\nconst rows = db.prepare(\"SELECT captured_at, received_at, payload, encrypted FROM events WHERE device_id=? AND kind='status' ORDER BY captured_at DESC LIMIT 8\").all(DEV);\nfor (const r of rows) {\n  try { const p = payload(r);\n    const perm = p.permissions || p;\n    console.log('STATUS captured', r.captured_at, 'received', r.received_at,\n      'configVersion', perm.configVersion, 'appVersion', perm.appVersion,\n      'foreground', perm.foregroundApp, 'battery', perm.batteryLevel ?? perm.battery);\n  } catch(e){ console.log('STATUS decrypt err', r.captured_at, String(e).slice(0,80)); }\n}\nEOF", "set -a; . /etc/andsv.env; set +a; timeout 60 /usr/local/bin/node --experimental-sqlite /tmp/sms5v.cjs; echo NODE_EXIT=$?"]}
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
