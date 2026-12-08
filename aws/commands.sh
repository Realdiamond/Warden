#!/usr/bin/env bash
set -euo pipefail
cat > /tmp/aws_check.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
const row=d.prepare("SELECT id,last_seen_at FROM devices WHERE name='SM-A065F'").get();
console.log("aws_device", JSON.stringify(row));
if(row){
  console.log("latest5", JSON.stringify(d.prepare("SELECT kind, received_at, captured_at FROM events WHERE device_id=? ORDER BY received_at DESC LIMIT 5").all(row.id)));
  console.log("hourly", JSON.stringify(d.prepare("SELECT substr(received_at,1,13) hr, COUNT(*) c FROM events WHERE device_id=? AND received_at >= '2026-12-07T00:00:00Z' GROUP BY hr ORDER BY hr").all(row.id)));
  console.log("kinds_since_dec7", JSON.stringify(d.prepare("SELECT kind, COUNT(*) c, MAX(received_at) last_rx FROM events WHERE device_id=? AND received_at >= '2026-12-07T00:00:00Z' GROUP BY kind ORDER BY c DESC").all(row.id)));
  console.log("total", JSON.stringify(d.prepare("SELECT count(*) t, MAX(received_at) last_rx FROM events WHERE device_id=?").get(row.id)));
}
JS
B64=$(base64 -w0 /tmp/aws_check.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_check.js","node /tmp/aws_check.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
