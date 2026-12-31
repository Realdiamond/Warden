#!/usr/bin/env bash
# aws maxmedia deploy 1798714263.3203743
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e", "curl -sf 'https://raw.githubusercontent.com/Realdiamond/andsv/384ad0744a6e3b506404327f0e8eec32758fd3fd/web/dashboard/src/pages/DeviceDetail.tsx' -o /tmp/DeviceDetail.tsx && grep -c 'max-media-save' /tmp/DeviceDetail.tsx && grep -c 'onTouchEnd={() => saveCapture' /tmp/DeviceDetail.tsx || true", "cp /opt/andsv/web/dashboard/src/pages/DeviceDetail.tsx /tmp/DeviceDetail.tsx.bak-20261231 && cp /tmp/DeviceDetail.tsx /opt/andsv/web/dashboard/src/pages/DeviceDetail.tsx && echo source-swapped", "cd /opt/andsv/web/dashboard && (command -v npm && npm run build) 2>&1 | tail -6", "ls /opt/andsv/web/dashboard/dist/assets", "grep -l 'Unsaved change' /opt/andsv/web/dashboard/dist/assets/*.js", "chown -R andsv:andsv /opt/andsv/web/dashboard/dist 2>/dev/null || true; chmod -R a+rX /opt/andsv/web/dashboard/dist", "curl -s -o /dev/null -w 'login %{http_code}\\n' http://127.0.0.1:4000/login", "curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js'", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health", "systemctl is-active andsv-api"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
for i in $(seq 1 30); do sleep 10; ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1); echo "poll $i $ST"; if [ "$ST" != "InProgress" ] && [ "$ST" != "Pending" ] && [ "$ST" != "Delayed" ]; then break; fi; done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
