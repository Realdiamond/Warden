#!/usr/bin/env bash
# incallnotif2 1798722146.2857618
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/incallnotif2.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst { createDecipheriv } = require('node:crypto');\nconst KEY = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY, 'hex');\nconst KEYCF = process.env.ANDSV_ENCRYPTION_KEY_CF ? Buffer.from(process.env.ANDSV_ENCRYPTION_KEY_CF, 'hex') : null;\nfunction dec(blob, key){ const p = blob.split('.');\n  if (p.length===3){ const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64')); d.setAuthTag(Buffer.from(p[1],'base64'));\n    return JSON.parse(Buffer.concat([d.update(Buffer.from(p[2],'base64')),d.final()]).toString('utf8')); }\n  const ct=Buffer.from(p[1],'base64'); const d=createDecipheriv('aes-256-gcm',key,Buffer.from(p[0],'base64'));\n  d.setAuthTag(ct.subarray(ct.length-16));\n  return JSON.parse(Buffer.concat([d.update(ct.subarray(0,ct.length-16)),d.final()]).toString('utf8')); }\nfunction payload(r){ if(!r.encrypted) return JSON.parse(r.payload);\n  try{ return dec(r.payload, KEY); }catch(e){ return dec(r.payload, KEYCF); } }\nfunction maskText(v){ if(v==null) return null; return String(v).replace(/\\+?[\\d][\\d\\s\\-()]{3,}\\d/g,(m)=>{const d=m.replace(/\\D/g,'');return d.length>=5?'***'+d.slice(-4):m;}).slice(0,200); }\nconst db = new DatabaseSync('/opt/andsv/andsv.db', { readOnly: true });\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nfor (const app of ['com.samsung.android.incallui','com.samsung.android.dialer']) {\n  const rows=db.prepare(`SELECT captured_at, received_at, payload, encrypted FROM events\n    WHERE device_id=? AND kind='message' AND source='notification' AND app=? ORDER BY captured_at`).all(DEV,app);\n  console.log('APP_EVENTS',app,rows.length);\n  for(const r of rows){ let p={}; try{p=payload(r);}catch(e){p={err:String(e).slice(0,80)};}\n    console.log('EV',JSON.stringify({app,captured_at:r.captured_at,received_at:r.received_at,title:maskText(p.title??p.sender??null),text:maskText(p.text??p.body??p.message??null),sender:maskText(p.sender??null),keys:Object.keys(p).join(',')})); }\n}\nEOF", "set -a; . /etc/andsv.env; set +a; /usr/local/bin/node --experimental-sqlite /tmp/incallnotif2.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
for i in $(seq 1 12); do
  sleep 15
  OUT=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
    --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1)
  STATUS=$(echo "$OUT" | python3 -c 'import sys,json; print(json.load(sys.stdin).get("Status",""))' 2>/dev/null || echo unknown)
  echo "POLL $i status=$STATUS"
  if [ "$STATUS" != "InProgress" ] && [ "$STATUS" != "Pending" ] && [ "$STATUS" != "Delayed" ]; then echo "$OUT"; break; fi
  if [ "$i" = "12" ]; then echo "$OUT"; fi
done
