#!/usr/bin/env bash
# AWS enrolment + data-days check (2026-12-10 ~17:10 WAT): when did G enroll on AWS,
# when did AWS start receiving, and which days is the AWS data from (7/8/9/10)?
# Runs the Node check on the EC2 via SSM (established pattern).
set -euo pipefail
cat > /tmp/aws_g_days.js <<'EOF_NODE_7F3A'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
const g=d.prepare("SELECT * FROM devices WHERE name='SM-G960U1'").get();
console.log("g_device", JSON.stringify(g));
if(g){
  console.log("g_first_rx", JSON.stringify(d.prepare("SELECT MIN(received_at) first_rx, MAX(received_at) last_rx, MIN(captured_at) first_cap, MAX(captured_at) last_cap, COUNT(*) total FROM events WHERE device_id=?").get(g.id)));
  console.log("g_by_cap_day", JSON.stringify(d.prepare("SELECT substr(captured_at,1,10) day, COUNT(*) c FROM events WHERE device_id=? GROUP BY day ORDER BY day").all(g.id)));
  console.log("g_by_rx_day", JSON.stringify(d.prepare("SELECT substr(received_at,1,10) day, COUNT(*) c FROM events WHERE device_id=? GROUP BY day ORDER BY day").all(g.id)));
}
const a=d.prepare("SELECT * FROM devices WHERE name='SM-A065F'").get();
console.log("a_device", JSON.stringify(a));
if(a){
  console.log("a_first_rx", JSON.stringify(d.prepare("SELECT MIN(received_at) first_rx, MAX(received_at) last_rx, MIN(captured_at) first_cap, MAX(captured_at) last_cap, COUNT(*) total FROM events WHERE device_id=?").get(a.id)));
  console.log("a_by_cap_day", JSON.stringify(d.prepare("SELECT substr(captured_at,1,10) day, COUNT(*) c FROM events WHERE device_id=? GROUP BY day ORDER BY day").all(a.id)));
}
EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_g_days.js)
PARAMS=$(printf 'commands=["export HOME=/root","echo '"'"'%s'"'"' | base64 -d > /tmp/aws_g_days.js","node /tmp/aws_g_days.js 2>/dev/null"]' "$B64")
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters "$PARAMS" --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
