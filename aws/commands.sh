#!/usr/bin/env bash
# aws verify 090 1798374548.4619102
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["systemctl is-active andsv-api; systemctl status andsv-api --no-pager | head -12", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health; curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[^\"]*\\.js' | head -1; curl -s -o /dev/null -w 'app-update unauth %{http_code}\\n' 'http://127.0.0.1:4000/v1/app-update?app=child'; curl -s -o /dev/null -w 'config unauth %{http_code}\\n' http://127.0.0.1:4000/v1/devices/test/config; curl -s -o /dev/null -w 'rules unauth %{http_code}\\n' http://127.0.0.1:4000/v1/rules", "/usr/local/bin/node --experimental-sqlite /tmp/count.cjs; journalctl -u andsv-api --since '-5 min' --no-pager | tail -8"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 60
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
