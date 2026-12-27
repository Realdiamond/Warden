#!/usr/bin/env bash
# calls load-all web deploy 1798360552.2001884
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e", "ls /opt/andsv/web/dashboard/dist/assets", "test -d /opt/andsv/web/dashboard/dist.bak-20261227-callsloadall || cp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-20261227-callsloadall; ls /opt/andsv/web/dashboard/dist.bak-20261227-callsloadall/assets && echo backup-ok", "curl -sf 'https://muse.ai/files/1514224838438374/1690652849223921/a1rb7lds5diuo0sqads8d8tx/dashboard-dist-20261227.tgz' -o /tmp/dashboard-dist-20261227.tgz && ls -la /tmp/dashboard-dist-20261227.tgz", "mkdir -p /tmp/dist-new-20261227 && tar xzf /tmp/dashboard-dist-20261227.tgz -C /tmp/dist-new-20261227 && ls /tmp/dist-new-20261227 /tmp/dist-new-20261227/assets", "grep -c 'Load all calls' /tmp/dist-new-20261227/assets/index-Bi6GxBal.js", "cp -a /tmp/dist-new-20261227/. /opt/andsv/web/dashboard/dist/ && echo swapped", "chown -R andsv:andsv /opt/andsv/web/dashboard/dist 2>/dev/null || true", "curl -s -o /dev/null -w 'login %{http_code}\\n' http://127.0.0.1:4000/login", "curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js'", "curl -s http://127.0.0.1:4000/assets/index-Bi6GxBal.js | grep -c 'Load all calls'", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health", "systemctl is-active andsv-api"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
