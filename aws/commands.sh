#!/usr/bin/env bash
# aws inspect for maxmedia deploy 1798714193.2360055
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e", "ls /opt/andsv | head -20; ls /opt/andsv/web/dashboard/dist/assets", "cd /opt/andsv && git rev-parse --short HEAD 2>/dev/null || echo no-git", "test -d /opt/andsv/web/dashboard/dist.bak-20261231-maxmedia || cp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-20261231-maxmedia; ls /opt/andsv/web/dashboard/dist.bak-20261231-maxmedia/assets && echo backup-ok"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 35
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
