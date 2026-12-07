#!/usr/bin/env bash
set -euo pipefail
cat > /tmp/aws_check.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
const row=d.prepare("SELECT id,last_seen_at FROM devices WHERE name='SM-A065F'").get();
console.log("aws_device", JSON.stringify(row));
if(row){ console.log("counts", JSON.stringify(d.prepare("SELECT kind, count(*) c, MAX(received_at) last_rx FROM events WHERE device_id=? GROUP BY kind ORDER BY c DESC").all(row.id))); console.log("total", JSON.stringify(d.prepare("SELECT count(*) t, MAX(received_at) last_rx FROM events WHERE device_id=?").get(row.id))); const s=d.prepare("SELECT received_at, payload FROM events WHERE device_id=? AND kind='status' ORDER BY received_at DESC LIMIT 1").get(row.id); console.log("latest_status", JSON.stringify(s ? {received_at:s.received_at, payload:s.payload.slice(0,1500)} : null)); }
JS
B64=$(base64 -w0 /tmp/aws_check.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_check.js","node /tmp/aws_check.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
sleep 25
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json
