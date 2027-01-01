#!/usr/bin/env bash
# Publish server list v3 AWS only 1798786949.8212776
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["set -e\ncp -a /etc/andsv.env /etc/andsv.env.bak-serverlist-v3-$(date +%Y%m%d%H%M%S)\nls -la /etc/andsv.env.bak-serverlist-v3-* | tail -1\ngrep -c '^ANDSV_SERVER_LIST_JSON=' /etc/andsv.env\npython3 - << 'PY'\nimport re\nv3 = '{\"version\":3,\"servers\":[{\"id\":\"aws\",\"name\":\"AWS (main)\",\"url\":\"https://d1yiq28wlvp26a.cloudfront.net\",\"role\":\"main\"}],\"signature\":\"pR0M0mK2keDU7g+IelcQV+MXXTCcJflaMy78LCTz5kOopgXpGqG+nsBR9ivc8IWPbUlAPyVaVyzk9nvajESgAg==\"}'\npath='/etc/andsv.env'\nlines=open(path).read().splitlines()\nout=[]; replaced=0\nfor line in lines:\n    if line.startswith('ANDSV_SERVER_LIST_JSON='):\n        out.append(\"ANDSV_SERVER_LIST_JSON='\" + v3 + \"'\"); replaced+=1\n    else:\n        out.append(line)\nassert replaced==1, replaced\nopen(path,'w').write(\"\\n\".join(out)+\"\\n\")\nprint('replaced', replaced)\nPY\ngrep '^ANDSV_SERVER_LIST_JSON=' /etc/andsv.env\nsystemctl restart andsv-api\nsleep 3\nsystemctl is-active andsv-api\ncurl -s http://127.0.0.1:4000/v1/server-list; echo\n"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
echo "CMD_ID $CMD_ID"
for i in $(seq 1 20); do
  sleep 15
  ST=$(aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 --query 'Status' --output text --region eu-north-1 2>/dev/null || echo Pending)
  echo "poll $i $ST"
  if [ "$ST" = "Success" ] || [ "$ST" = "Failed" ] || [ "$ST" = "TimedOut" ] || [ "$ST" = "Cancelled" ]; then break; fi
done
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
