#!/usr/bin/env bash
# ping 1798724156.544852
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["echo PING_OK; date -u; uptime"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters file:///tmp/ssm-params.json --query 'Command.CommandId' --output text --region eu-north-1)
echo CMD=$CMD_ID
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do sleep 15; aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1; done
