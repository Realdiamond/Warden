#!/usr/bin/env bash
set -euo pipefail
cat > /tmp/check.js <<'JS'
const {DatabaseSync}=require("node:sqlite");
const d=new DatabaseSync("/opt/andsv/andsv.db");
console.log("events", JSON.stringify(d.prepare("SELECT count(*) c FROM events").get()));
console.log("media", JSON.stringify(d.prepare("SELECT count(*) c FROM events WHERE kind='media'").get()));
console.log("kinds", JSON.stringify(d.prepare("SELECT kind, count(*) c FROM events GROUP BY kind").all()));
console.log("devices", JSON.stringify(d.prepare("SELECT id,name FROM devices").all()));
console.log("latest", JSON.stringify(d.prepare("SELECT kind, received_at FROM events ORDER BY received_at DESC LIMIT 5").all()));
JS
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","node /tmp/check.js","journalctl -u andsv-api --no-pager --since \"19:30\" | grep -iE \"media\" | tail -20"]' --query 'Command.CommandId' --output text)
sleep 20
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json
