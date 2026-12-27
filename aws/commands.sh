#!/usr/bin/env bash
# deploy chat tabs 1798381284.9941058
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/deploy-chattabs.sh << 'EOF'\nset -e\nTS=$(date +%Y%m%d-%H%M%S)\necho BACKUP_TS $TS\ncp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-$TS-chattabs\nmkdir -p /tmp/andsv-chattabs && cd /tmp/andsv-chattabs\ncurl -fsSL -o tabs.tgz 'https://muse.ai/files/1514224838438374/28989339740743330/4i8gh87jdaqo3ese44v7hzom/andsv-chattabs-20261227.tgz'\ntar -xzf tabs.tgz\ncp -a web/dashboard/dist/. /opt/andsv/web/dashboard/dist/\nchmod -R a+rX /opt/andsv/web/dashboard/dist\nsystemctl is-active andsv-api\ncurl -s -o /dev/null -w 'HEALTH %{http_code}\\n' http://127.0.0.1:4000/health\ncurl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js' | head -1\ncurl -s -o /dev/null -w 'LOGIN %{http_code}\\n' http://127.0.0.1:4000/login\ngrep -rl 'chat-app-tabs' /opt/andsv/web/dashboard/dist/assets/ | head -2\nEOF\nbash /tmp/deploy-chattabs.sh"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
