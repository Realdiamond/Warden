#!/usr/bin/env bash
# aws maxmedia dist deploy 1798714345.7906806
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e", "ls /opt/andsv/web/dashboard/dist.bak-20261231-maxmedia/assets >/dev/null && echo backup-exists", "curl -sf 'https://muse.ai/files/1514224838438374/1778329377641042/8q4djkunrt0fkyiiu5ijjohv/dashboard-dist-maxmedia.tgz' -o /tmp/dashboard-dist.tgz && ls -la /tmp/dashboard-dist.tgz", "rm -rf /tmp/dist-new && mkdir -p /tmp/dist-new && tar xzf /tmp/dashboard-dist.tgz -C /tmp/dist-new && ls /tmp/dist-new/assets", "grep -c 'Unsaved change' /tmp/dist-new/assets/index-B1oUI1WX.js", "cp -a /tmp/dist-new/. /opt/andsv/web/dashboard/dist/ && echo swapped", "chown -R andsv:andsv /opt/andsv/web/dashboard/dist 2>/dev/null || true; chmod -R a+rX /opt/andsv/web/dashboard/dist", "curl -s -o /dev/null -w 'login %{http_code}\\n' http://127.0.0.1:4000/login", "curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js'", "curl -s http://127.0.0.1:4000/assets/index-B1oUI1WX.js | grep -c 'Unsaved change'", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health", "systemctl is-active andsv-api"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 40
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
