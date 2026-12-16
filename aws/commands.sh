#!/usr/bin/env bash
# Probe EC2 layout for dashboard deploy
set -uo pipefail
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters '{"commands":["systemctl cat andsv-api 2>/dev/null | head -20","ls /opt/andsv | head -20","find /opt -maxdepth 4 -name dist -type d 2>/dev/null | head","ls -la /opt/andsv/web/dashboard 2>/dev/null | head","df -h / | tail -1"]}' \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "command: $CMD_ID"
sleep 25
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
