#!/usr/bin/env bash
# aws verify2 090 1798374915.162566
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health; curl -s -o /dev/null -w 'login %{http_code}\\n' http://127.0.0.1:4000/login; curl -s -w '\\napp-update unauth %{http_code}\\n' 'http://127.0.0.1:4000/v1/app-update?app=child'; curl -s -o /dev/null -w 'config unauth %{http_code}\\n' http://127.0.0.1:4000/v1/devices/test/config; curl -s -o /dev/null -w 'rules unauth %{http_code}\\n' http://127.0.0.1:4000/v1/rules; systemctl is-active andsv-api", "/usr/local/bin/node --experimental-sqlite /tmp/count.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
