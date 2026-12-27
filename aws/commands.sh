#!/usr/bin/env bash
# aws deploy 090 1798374420.5558536
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e; TS=20261227-090; cp -a /opt/andsv/services/api/src /opt/andsv/services/api/src.bak-$TS; cp -a /opt/andsv/packages/shared/src /opt/andsv/packages/shared/src.bak-$TS; cp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-$TS; echo BACKUPS_DONE; ls -d /opt/andsv/services/api/src.bak-$TS /opt/andsv/packages/shared/src.bak-$TS /opt/andsv/web/dashboard/dist.bak-$TS", "set -e; mkdir -p /tmp/andsv090 && cd /tmp/andsv090 && curl -sfL -o deploy.tgz 'https://muse.ai/files/1514224838438374/1500841602025985/fhc1fuae39xptouf7xgjlab6/andsv-090-deploy.tgz' && tar xzf deploy.tgz && ls services/api/src/routes/app-update.ts services/api/src/remote-config.ts web/dashboard/dist/assets/index-B1xVhOsm.js && grep -c captureSms web/dashboard/dist/assets/index-B1xVhOsm.js", "set -e; cp -a /tmp/andsv090/services/api/src/. /opt/andsv/services/api/src/; cp -a /tmp/andsv090/packages/shared/src/. /opt/andsv/packages/shared/src/; cp -a /tmp/andsv090/web/dashboard/dist/. /opt/andsv/web/dashboard/dist/; echo COPIED; systemctl restart andsv-api; sleep 5; systemctl is-active andsv-api", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health; curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[^\"]*\\.js' | head -1; curl -s -o /dev/null -w 'app-update unauth %{http_code}\\n' 'http://127.0.0.1:4000/v1/app-update?app=child'; curl -s -o /dev/null -w 'config unauth %{http_code}\\n' http://127.0.0.1:4000/v1/devices/test/config; curl -s -o /dev/null -w 'rules unauth %{http_code}\\n' http://127.0.0.1:4000/v1/rules", "/usr/local/bin/node --experimental-sqlite /tmp/count.cjs; journalctl -u andsv-api --since '-2 min' --no-pager | tail -5"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 90
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
