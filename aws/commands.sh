#!/usr/bin/env bash
# deploy hide rules 1798380310.6852431
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/deploy-hide.sh << 'EOF'\n\nset -e\nTS=$(date +%Y%m%d-%H%M%S)\necho BACKUP_TS $TS\ncp -a /opt/andsv/services/api/src /opt/andsv/services/api/src.bak-$TS-hide\ncp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-$TS-hide\nmkdir -p /tmp/andsv-hide && cd /tmp/andsv-hide\ncurl -fsSL -o fix.tgz 'https://muse.ai/files/1514224838438374/1498762475062214/homjrn1xehph0mxbblyp0p7r/andsv-hide-20261227.tgz'\ntar -xzf fix.tgz\ncp -a services/api/src/. /opt/andsv/services/api/src/\ncp -a web/dashboard/dist/. /opt/andsv/web/dashboard/dist/\nchmod -R a+rX /opt/andsv/services/api/src /opt/andsv/web/dashboard/dist\ngrep -c hiddenNotifications /opt/andsv/services/api/src/remote-config.ts\nsystemctl restart andsv-api\nsleep 3\nsystemctl is-active andsv-api\ncurl -s -o /dev/null -w 'HEALTH %{http_code}\\n' http://127.0.0.1:4000/health\ncurl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js' | head -1\ncurl -s -o /dev/null -w 'LOGIN %{http_code}\\n' http://127.0.0.1:4000/login\nEOF\nbash /tmp/deploy-hide.sh"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
