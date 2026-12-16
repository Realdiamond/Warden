#!/usr/bin/env bash
# Deploy dashboard build and watch fix to AWS
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["mkdir -p /opt/andsv/web/dashboard/dist/assets", "curl -sf https://andsv-api.homegoing.workers.dev/login -o /opt/andsv/web/dashboard/dist/index.html && echo index-ok", "curl -sf https://andsv-api.homegoing.workers.dev/assets/index-jhx4mnGI.js -o /opt/andsv/web/dashboard/dist/assets/index-jhx4mnGI.js && echo js-ok", "curl -sf https://andsv-api.homegoing.workers.dev/assets/index-DiZg0afS.css -o /opt/andsv/web/dashboard/dist/assets/index-DiZg0afS.css && echo css-ok", "grep -c Filter.location.by.day /opt/andsv/web/dashboard/dist/assets/index-jhx4mnGI.js", "cp /opt/andsv/services/api/src/routes/watch.ts /opt/andsv/services/api/src/routes/watch.ts.bak-20261216 2>/dev/null; curl -sf https://raw.githubusercontent.com/Realdiamond/andsv/andsv/services/api/src/routes/watch.ts -o /opt/andsv/services/api/src/routes/watch.ts && echo watch-ok", "chown -R andsv:andsv /opt/andsv/web/dashboard/dist /opt/andsv/services/api/src/routes/watch.ts", "systemctl restart andsv-api && sleep 4 && systemctl is-active andsv-api", "curl -s -o /dev/null -w login:%{http_code} http://127.0.0.1:4000/login; echo", "curl -s http://127.0.0.1:4000/assets/index-jhx4mnGI.js | grep -c Filter.location.by.day", "curl -s -o /dev/null -w health:%{http_code} http://127.0.0.1:4000/health; echo"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "command: $CMD_ID"
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
