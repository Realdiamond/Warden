#!/usr/bin/env bash
set -euo pipefail
cat > /tmp/aws_diag.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
const row=d.prepare("SELECT id FROM devices WHERE name='SM-A065F'").get();
const s=d.prepare("SELECT received_at, payload FROM events WHERE device_id=? AND kind='status' ORDER BY received_at DESC LIMIT 2").all(row.id);
console.log(JSON.stringify(s.map(x=>({received_at:x.received_at, payload:x.payload.slice(0,4000)}))));
JS
B64=$(base64 -w0 /tmp/aws_diag.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_diag.js","node /tmp/aws_diag.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
sleep 25
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json
