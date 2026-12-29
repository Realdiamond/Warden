#!/usr/bin/env bash
# deploy media paging 1798543611.6203415
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/deploy-media.sh << 'EOF'\nset -e\nexport PATH=/usr/local/bin:$PATH\nTS=$(date +%Y%m%d-%H%M%S)\necho BACKUP_TS $TS\ncp -a /opt/andsv/web/dashboard/dist /opt/andsv/web/dashboard/dist.bak-$TS-mediapaging\nrm -rf /tmp/andsv-src\ngit clone --depth 1 --branch andsv https://github.com/Realdiamond/andsv.git /tmp/andsv-src\ncd /tmp/andsv-src/web/dashboard\nnpm install --no-audit --no-fund >/tmp/npm.log 2>&1 || { tail -20 /tmp/npm.log; exit 1; }\nnpm run build >/tmp/build.log 2>&1 || { tail -20 /tmp/build.log; exit 1; }\ncp -a dist/. /opt/andsv/web/dashboard/dist/\nchmod -R a+rX /opt/andsv/web/dashboard/dist\nsystemctl is-active andsv-api\ncurl -s -o /dev/null -w 'HEALTH %{http_code}\\n' http://127.0.0.1:4000/health\ncurl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[A-Za-z0-9_-]*\\.js' | head -1\ncurl -s -o /dev/null -w 'LOGIN %{http_code}\\n' http://127.0.0.1:4000/login\ngrep -rl 'Load all media' /opt/andsv/web/dashboard/dist/assets/ | head -2\nEOF\nbash /tmp/deploy-media.sh"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
for i in $(seq 1 20); do sleep 30; ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1); echo "poll $i $ST"; if [ "$ST" != "InProgress" ] && [ "$ST" != "Pending" ]; then break; fi; done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
