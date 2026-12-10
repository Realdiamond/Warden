#!/usr/bin/env bash
# AWS enrolment + data-days check (2026-12-10 ~17:10 WAT): when did G enroll on AWS,
# when did AWS start receiving, and which days is the AWS data from (7/8/9/10)?
set -euo pipefail
export HOME=/root
cat > /tmp/aws_g_days.js <<'JS'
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
JS
node /tmp/aws_g_days.js
