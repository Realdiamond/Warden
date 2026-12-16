#!/usr/bin/env bash
# Probe EC2 git checkout state
set -uo pipefail
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters '{"commands":["cd /opt/andsv && git remote -v | head -2","cd /opt/andsv && git branch --show-current && git log --oneline -1","ls /opt/andsv/web/dashboard/dist 2>/dev/null || echo NO_DIST","curl -s -o /dev/null -w \"local api %{http_code}\" http://127.0.0.1:4000/login || curl -s -o /dev/null -w \"local api %{http_code}\" http://127.0.0.1:8080/login","ss -ltnp 2>/dev/null | grep node | head -3"]}' \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "command: $CMD_ID"
sleep 25
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
