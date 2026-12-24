#!/usr/bin/env bash
# perm 1798153175.1826391
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/perm.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst { createDecipheriv } = require('node:crypto');\nconst KEY = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY, 'hex');\nconst KEYCF = process.env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(process.env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;\nfunction dec(blob, key){ const p = blob.split('.');\n  if (p.length===3){ const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64')); d.setAuthTag(Buffer.from(p[1],'base64'));\n    return JSON.parse(Buffer.concat([d.update(Buffer.from(p[2],'base64')),d.final()]).toString('utf8')); }\n  const ct=Buffer.from(p[1],'base64'); const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64'));\n  d.setAuthTag(ct.subarray(ct.length-16));\n  return JSON.parse(Buffer.concat([d.update(ct.subarray(0,ct.length-16)),d.final()]).toString('utf8')); }\nfunction payload(r){ if(!r.encrypted) return JSON.parse(r.payload);\n  try{ return dec(r.payload, KEY); }catch(e){ return dec(r.payload, KEYCF); } }\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst rows = db.prepare(`SELECT captured_at, payload, encrypted FROM events\n  WHERE device_id=? AND kind='status' AND captured_at >= '2026-12-24T14:00:00Z' ORDER BY captured_at`).all(DEV);\nlet prev='';\nfor (const r of rows){ try{ const p=payload(r); const cur=JSON.stringify(p.permissions||p);\n  if(cur!==prev){ console.log('PERM', r.captured_at, cur.slice(0,800)); prev=cur; } }catch(e){} }\nconsole.log('COUNT', rows.length, 'LAST', rows.length?rows[rows.length-1].captured_at:null);\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/perm.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 90
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
