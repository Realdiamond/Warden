#!/usr/bin/env bash
set -euo pipefail
B64=$(cat /tmp/check.js 2>/dev/null || echo "")
cat > /tmp/aws_g960.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
console.log("devices", JSON.stringify(d.prepare("SELECT id,name,app_version,last_seen_at FROM devices").all()));
const row=d.prepare("SELECT id FROM devices WHERE name='SM-G960U1'").get();
console.log("g960", JSON.stringify(row));
if(row){ console.log("counts", JSON.stringify(d.prepare("SELECT kind, count(*) c, MAX(received_at) last_rx FROM events WHERE device_id=? GROUP BY kind").all(row.id))); console.log("latest", JSON.stringify(d.prepare("SELECT kind, received_at FROM events WHERE device_id=? ORDER BY received_at DESC LIMIT 3").all(row.id))); }
JS
B64=$(base64 -w0 /tmp/aws_g960.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_g960.js","node /tmp/aws_g960.js"]' --query 'Command.CommandId' --output text)
sleep 20
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json
