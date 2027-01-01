#!/usr/bin/env bash
# Probe Andsv dashboard path on EC2
# run: 1798791220.220
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs=require('fs');
for(const p of ['/opt/andsv','/opt/andsv/web/dashboard/dist','/opt/andsv/dashboard','/srv/andsv']){try{console.log(p, fs.readdirSync(p).slice(0,20).join(','))}catch(e){console.log(p,'ERR',e.code)}}
try{console.log('index',fs.readFileSync('/opt/andsv/web/dashboard/dist/index.html','utf8').match(/assets\/index-[^"]+/g))}catch(e){console.log('index ERR',e.code)}

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
