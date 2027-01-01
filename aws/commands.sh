#!/usr/bin/env bash
# Deploy Settings page dashboard bundle to AWS
# run: 1798791266.046
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs=require('fs'),crypto=require('crypto');
(async()=>{
 const base='https://andsv-api.homegoing.workers.dev';
 const dist='/opt/andsv/web/dashboard/dist';
 fs.copyFileSync(dist+'/index.html', dist+'/index.html.bak-settings-page');
 for(const f of ['index.html','assets/index-ptkgv37u.js','assets/index-CNKuCE2I.css']){
   const r=await fetch(base+'/'+(f==='index.html'?'login':f));
   if(!r.ok) throw new Error(f+' '+r.status);
   const buf=Buffer.from(await r.arrayBuffer());
   fs.mkdirSync(dist+'/assets',{recursive:true});
   fs.writeFileSync(dist+'/'+f,buf);
   console.log(f,buf.length,crypto.createHash('sha256').update(buf).digest('hex').slice(0,16));
 }
 console.log('index refs',fs.readFileSync(dist+'/index.html','utf8').match(/assets\/index-[^"]+/g));
})().catch(e=>{console.log('ERR',e.message);process.exit(1)});

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
