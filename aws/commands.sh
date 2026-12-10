#!/usr/bin/env bash
# AWS enrolment check after Dec 10 reset (2026-12-10 ~07:05 WAT): has G enrolled on AWS yet, and is A still sending?
set -euo pipefail
cat > /tmp/aws_check.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
console.log("all_devices", JSON.stringify(d.prepare("SELECT id, name, last_seen_at FROM devices").all()));
const g=d.prepare("SELECT id,last_seen_at FROM devices WHERE name='SM-G960U1'").get();
console.log("g_device", JSON.stringify(g));
if(g){
  console.log("g_latest5", JSON.stringify(d.prepare("SELECT kind, received_at, captured_at FROM events WHERE device_id=? ORDER BY received_at DESC LIMIT 5").all(g.id)));
  console.log("g_total", JSON.stringify(d.prepare("SELECT count(*) t, MAX(received_at) last_rx FROM events WHERE device_id=?").get(g.id)));
  console.log("g_kinds", JSON.stringify(d.prepare("SELECT kind, COUNT(*) c, MAX(received_at) last_rx FROM events WHERE device_id=? GROUP BY kind ORDER BY c DESC").all(g.id)));
}
const a=d.prepare("SELECT id,last_seen_at FROM devices WHERE name='SM-A065F'").get();
console.log("a_device", JSON.stringify(a));
if(a){
  console.log("a_latest5", JSON.stringify(d.prepare("SELECT kind, received_at, captured_at FROM events WHERE device_id=? ORDER BY received_at DESC LIMIT 5").all(a.id)));
  console.log("a_total", JSON.stringify(d.prepare("SELECT count(*) t, MAX(received_at) last_rx FROM events WHERE device_id=?").get(a.id)));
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
