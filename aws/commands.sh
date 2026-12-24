#!/usr/bin/env bash
# web paging deploy 1798126764.4011357
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e", "ls /opt/andsv/web/dashboard/dist/assets", "test -d /opt/andsv/web/dashboard/dist.bak-20261224-webpaging || cp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-20261224-webpaging; ls /opt/andsv/web/dashboard/dist.bak-20261224-webpaging/assets && echo backup-ok", "curl -sf 'https://muse.ai/files/1514224838438374/1202444046285378/eofw2v1ihvv5yujw6e099t5f/dashboard-dist-20261224.tgz' -o /tmp/dashboard-dist.tgz && ls -la /tmp/dashboard-dist.tgz", "mkdir -p /tmp/dist-new && tar xzf /tmp/dashboard-dist.tgz -C /tmp/dist-new && ls /tmp/dist-new /tmp/dist-new/assets", "grep -c 'safety limit for one tap' /tmp/dist-new/assets/index-ClgXiTb2.js", "rm -rf /opt/andsv/web/dashboard/dist/assets && cp -a /tmp/dist-new/. /opt/andsv/web/dashboard/dist/ && echo swapped", "chown -R andsv:andsv /opt/andsv/web/dashboard/dist 2>/dev/null || true", "curl -s -o /dev/null -w 'login %{http_code}\\n' http://127.0.0.1:4000/login", "curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js'", "curl -s http://127.0.0.1:4000/assets/index-ClgXiTb2.js | grep -c 'safety limit for one tap'", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health", "systemctl is-active andsv-api"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 40
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
