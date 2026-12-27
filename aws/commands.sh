#!/usr/bin/env bash
# aws error 090 1798374633.8833373
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["journalctl -u andsv-api --since '-10 min' --no-pager | grep -B2 -A2 'Cannot find\\|Error' | head -30; ls /opt/andsv/services/api/src/ /opt/andsv/services/api/src/routes/; ls /opt/andsv/node_modules | head; ls /opt/andsv/services/api/node_modules 2>/dev/null | head -3"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
