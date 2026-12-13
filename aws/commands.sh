#!/usr/bin/env bash
# AWS health check: API process, disk, memory, recent service logs
# run: HEALTH1
set -uo pipefail
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters '{"commands":["systemctl is-active andsv-api 2>/dev/null || systemctl list-units --type=service --state=running --no-legend | head -20","df -h / /opt 2>/dev/null | tail -3","free -m | head -2","uptime","journalctl -u andsv-api --since \"-2 hours\" --no-pager -n 15 2>/dev/null | tail -15"]}' \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "command: $CMD_ID"
sleep 20
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
