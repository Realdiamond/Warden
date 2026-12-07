#!/usr/bin/env bash
set -euo pipefail
cat > /tmp/aws_sync.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
const row=d.prepare("SELECT id FROM devices WHERE name='SM-A065F'").get();
console.log("aws_device", JSON.stringify(row));
if(row){ console.log("counts", JSON.stringify(d.prepare("SELECT kind, count(*) c, MAX(received_at) last_rx FROM events WHERE device_id=? GROUP BY kind ORDER BY c DESC").all(row.id))); console.log("total", JSON.stringify(d.prepare("SELECT count(*) t, MAX(received_at) last_rx FROM events WHERE device_id=?").get(row.id))); console.log("latest5", JSON.stringify(d.prepare("SELECT kind, received_at FROM events WHERE device_id=? ORDER BY received_at DESC LIMIT 5").all(row.id))); }
console.log("all_devices", JSON.stringify(d.prepare("SELECT name, count(*) t FROM devices LEFT JOIN events ON events.device_id=devices.id GROUP BY devices.id").all()));
JS
B64=$(base64 -w0 /tmp/aws_sync.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_sync.js","node /tmp/aws_sync.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
sleep 25
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json
