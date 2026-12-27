#!/usr/bin/env bash
# aws pre-deploy check 090 1798374279.5013885
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["ls /opt/andsv; echo ---; ls /opt/andsv/services 2>/dev/null; ls /opt/andsv/web/dashboard 2>/dev/null; systemctl cat andsv-api 2>/dev/null | grep -E 'ExecStart|WorkingDirectory|EnvironmentFile'", "cat > /tmp/count.cjs << 'EOF'\nconst {DatabaseSync}=require('node:sqlite');\nconst db=new DatabaseSync('/opt/andsv/andsv.db',{readOnly:true});\nconsole.log('EVENTS_TOTAL', db.prepare('SELECT COUNT(*) c FROM events').get().c);\nconsole.log('G_EVENTS', db.prepare(\"SELECT COUNT(*) c FROM events WHERE device_id='7f98f21c-a5bc-428d-b83a-99849549d4b3'\").get().c);\nEOF\n/usr/local/bin/node --experimental-sqlite /tmp/count.cjs", "curl -s -o /dev/null -w 'health %{http_code}\\n' http://127.0.0.1:4000/health; curl -s http://127.0.0.1:4000/login | grep -o 'assets/index-[^\"]*\\.js' | head -1; systemctl is-active andsv-api"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 60
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
