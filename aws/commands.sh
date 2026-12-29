#!/usr/bin/env bash
# serverlist v2 retry 1798566635.3023696
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cp /etc/andsv.env /etc/andsv.env.bak-serverlist-v2b", "grep -v '^ANDSV_SERVER_LIST_JSON=' /etc/andsv.env > /tmp/andsv.env.new && mv /tmp/andsv.env.new /etc/andsv.env", "echo QU5EU1ZfU0VSVkVSX0xJU1RfSlNPTj0neyJ2ZXJzaW9uIjoyLCJzZXJ2ZXJzIjpbeyJpZCI6ImF3cyIsIm5hbWUiOiJBV1MgKG1haW4pIiwidXJsIjoiaHR0cHM6Ly9kMXlpcTI4d2x2cDI2YS5jbG91ZGZyb250Lm5ldCIsInJvbGUiOiJtYWluIn0seyJpZCI6ImNsb3VkZmxhcmUiLCJuYW1lIjoiQ2xvdWRmbGFyZSAobWlycm9yKSIsInVybCI6Imh0dHBzOi8vYW5kc3YtYXBpLmhvbWVnb2luZy53b3JrZXJzLmRldiIsInJvbGUiOiJtaXJyb3IifV0sInNpZ25hdHVyZSI6ImU5TytxMWpVY1gyZkxYeUtmZjg0MHRzbkpuWGhsMnAvSjhVS1RQYlQ0ZlRJRGZXMGpHQ0Q2RGJXUG5vTmx1eTZ4dm83SHFSVFpHTVRUMnJFOTZCRENBPT0ifScK | base64 -d >> /etc/andsv.env", "grep -c '^ANDSV_SERVER_LIST_JSON=' /etc/andsv.env", "systemctl restart andsv-api", "sleep 3", "systemctl is-active andsv-api", "curl -s http://127.0.0.1:4000/v1/server-list; echo"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 45
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
