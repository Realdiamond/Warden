#!/usr/bin/env bash
# media 1798176098.217907
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/media.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst { createDecipheriv } = require('node:crypto');\nconst KEY = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY, 'hex');\nconst KEYCF = process.env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(process.env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;\nfunction dec(blob, key){ const p = blob.split('.');\n  if (p.length===3){ const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64')); d.setAuthTag(Buffer.from(p[1],'base64'));\n    return JSON.parse(Buffer.concat([d.update(Buffer.from(p[2],'base64')),d.final()]).toString('utf8')); }\n  const ct=Buffer.from(p[1],'base64'); const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64'));\n  d.setAuthTag(ct.subarray(ct.length-16));\n  return JSON.parse(Buffer.concat([d.update(ct.subarray(0,ct.length-16)),d.final()]).toString('utf8')); }\nfunction payload(r){ if(!r.encrypted) return JSON.parse(r.payload);\n  try{ return dec(r.payload, KEY); }catch(e){ return dec(r.payload, KEYCF); } }\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst rows = db.prepare(`SELECT captured_at, received_at, payload, encrypted, app FROM events\n  WHERE device_id=? AND kind='media' ORDER BY received_at DESC LIMIT 12`).all(DEV);\nfor (const r of rows){ try{ const p=payload(r); const slim={};\n  for(const [k,v] of Object.entries(p)) if(typeof v!=='object'||v===null) slim[k]=String(v).slice(0,160);\n  console.log('MEDIA', r.captured_at, r.received_at, r.app, JSON.stringify(slim)); }catch(e){ console.log('MEDIA-ERR', r.captured_at, r.received_at); } }\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/media.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 60
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
