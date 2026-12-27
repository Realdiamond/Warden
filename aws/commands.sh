#!/usr/bin/env bash
# aws perms fix 090 1798374828.9473474
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["systemctl cat andsv-api | grep -iE '^User|^Group'; ls -la /opt/andsv/services/api/src/server.ts /opt/andsv/web/dashboard/dist/index.html; chmod -R a+rX /opt/andsv/services/api/src /opt/andsv/packages/shared/src /opt/andsv/web/dashboard/dist; systemctl restart andsv-api; sleep 6; systemctl is-active andsv-api; curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health; curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[^\"]*\\.js' | head -1"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
