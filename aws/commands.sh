#!/usr/bin/env bash
# serverlist v2 1798566545.3927033
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cp /etc/andsv.env /etc/andsv.env.bak-serverlist-v2", "grep -v '^ANDSV_SERVER_LIST_JSON=' /etc/andsv.env > /tmp/andsv.env.new && mv /tmp/andsv.env.new /etc/andsv.env", "echo \"ANDSV_SERVER_LIST_JSON='{\"version\":2,\"servers\":[{\"id\":\"aws\",\"name\":\"AWS (main)\",\"url\":\"https://d1yiq28wlvp26a.cloudfront.net\",\"role\":\"main\"},{\"id\":\"cloudflare\",\"name\":\"Cloudflare (mirror)\",\"url\":\"https://andsv-api.homegoing.workers.dev\",\"role\":\"mirror\"}],\"signature\":\"e9O+q1jUcX2fLXyKff840tsnJnXhl2p/J8UKTPbT4fTIDfW0jGCD6DbWPnoNluy6xvo7HqRTZGMTT2rE96BDCA==\"}'\" >> /etc/andsv.env", "systemctl restart andsv-api", "sleep 3", "systemctl is-active andsv-api", "curl -s http://127.0.0.1:4000/v1/server-list; echo", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health || true"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
