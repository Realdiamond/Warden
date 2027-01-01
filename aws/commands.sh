#!/usr/bin/env bash
# Check G status before server removal retry 1798786723.1310096
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/stcheck.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst { createDecipheriv } = require('node:crypto');\nconst KEY = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY, 'hex');\nconst KEYCF = process.env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(process.env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;\nfunction dec(blob, key){ const p = blob.split('.');\n  if (p.length===3){ const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64')); d.setAuthTag(Buffer.from(p[1],'base64'));\n    return JSON.parse(Buffer.concat([d.update(Buffer.from(p[2],'base64')),d.final()]).toString('utf8')); }\n  const ct=Buffer.from(p[1],'base64'); const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64'));\n  d.setAuthTag(ct.subarray(ct.length-16));\n  return JSON.parse(Buffer.concat([d.update(ct.subarray(0,ct.length-16)),d.final()]).toString('utf8')); }\nfunction payload(r){ if(!r.encrypted) return JSON.parse(r.payload);\n  try{ return dec(r.payload, KEY); }catch(e){ return dec(r.payload, KEYCF); } }\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconsole.log('DEVICE', JSON.stringify(db.prepare('SELECT last_seen_at, app_version FROM devices WHERE id=?').get(DEV)));\nconst st = db.prepare(`SELECT captured_at, received_at, payload, encrypted FROM events WHERE device_id=? AND kind='status' ORDER BY captured_at DESC LIMIT 1`).get(DEV);\nconst p = payload(st);\nconsole.log('STATUS_AT', st.captured_at, 'REC', st.received_at);\nconsole.log('SUMMARY', JSON.stringify({appVersion:p.appVersion,configVersion:p.configVersion,battery:p.battery,charging:p.charging,foregroundApp:p.foregroundApp,quarantinedCount:p.quarantinedCount,outbox:p.outbox,destinations:p.destinations,storageFree:p.storageFreeBytes||p.storageFree}));\nconst latest = db.prepare(`SELECT kind, source, app, MAX(captured_at) last_cap, MAX(received_at) last_rec FROM events WHERE device_id=? GROUP BY kind`).all(DEV);\nfor (const r of latest) console.log('LATEST', r.kind, r.last_cap, r.last_rec);\nconsole.log('SERVER_LIST_ENV', process.env.ANDSV_SERVER_LIST_JSON || 'NOT_SET');\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/stcheck.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "CMD_ID $CMD_ID"
for i in $(seq 1 20); do
  sleep 15
  ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1 2>/dev/null || echo Pending)
  echo "poll $i $ST"
  if [ "$ST" = "Success" ] || [ "$ST" = "Failed" ] || [ "$ST" = "TimedOut" ] || [ "$ST" = "Cancelled" ]; then break; fi
done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
