#!/usr/bin/env bash
# deploy capture fix 1798379287.1881833
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/deploy-fix.sh << 'EOF'\n\nset -e\nTS=$(date +%Y%m%d-%H%M%S)\necho BACKUP_TS $TS\ncp -a /opt/andsv/services/api/src /opt/andsv/services/api/src.bak-$TS-capturefix\ncp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-$TS-capturefix\nmkdir -p /tmp/andsv-fix && cd /tmp/andsv-fix\ncurl -fsSL -o fix.tgz 'https://muse.ai/files/1514224838438374/1738701128047882/awle9qge9a8zc0vluzo8fyiy/andsv-fix-20261227.tgz'\ntar -xzf fix.tgz\ncp -a services/api/src/. /opt/andsv/services/api/src/\ncp -a web/dashboard/dist/. /opt/andsv/web/dashboard/dist/\nchmod -R a+rX /opt/andsv/services/api/src /opt/andsv/web/dashboard/dist\ngrep -c \"explicit flat media\" /opt/andsv/services/api/src/remote-config.ts\ngrep -o 'assets/index-[A-Za-z0-9_-]*\\.js' /opt/andsv/web/dashboard/dist/index.html\nsystemctl restart andsv-api\nsleep 3\nsystemctl is-active andsv-api\ncurl -s -o /dev/null -w 'HEALTH %{http_code}\\n' http://127.0.0.1:4000/health\ncurl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js' | head -1\ncurl -s -o /dev/null -w 'LOGIN %{http_code}\\n' http://127.0.0.1:4000/login\nEOF\nbash /tmp/deploy-fix.sh"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
