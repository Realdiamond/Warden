#!/usr/bin/env bash
set -euo pipefail
aws ssm describe-instance-information --region eu-north-1 --filters "Key=InstanceIds,Values=i-08b3690e102705963" --query 'InstanceInformationList[].{InstanceId:InstanceId,PingStatus:PingStatus}' --output json
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["cd /opt/andsv && git fetch origin andsv && git checkout origin/andsv -- services packages && systemctl restart andsv-api && sleep 3 && curl -s http://127.0.0.1:4000/health && echo && curl -s http://127.0.0.1:4000/v1/server-list | head -c 200"]' --query 'Command.CommandId' --output text)
echo "command $CMD"
sleep 35
aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json
