#!/usr/bin/env bash
# Deploy /cld one-line fix (commit 05a1201f): #app display block after sign-in
# run: 1797006262.481
set -euo pipefail
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root", "set -e", "cd /opt/andsv && git config --global --add safe.directory /opt/andsv", "cd /opt/andsv && git fetch origin andsv", "cd /opt/andsv && git rev-parse origin/andsv", "cd /opt/andsv && git checkout origin/andsv -- services/api/src/routes/cld.ts services/api/test/cld-page.test.ts", "cd /opt/andsv && grep -c 'style.display=\"block\"' services/api/src/routes/cld.ts", "cd /opt/andsv && grep -c 'style.display=\"\"' services/api/src/routes/cld.ts || echo \"0 old-line matches\"", "sudo systemctl restart andsv-api", "systemctl is-active andsv-api", "sleep 5; curl -sf http://localhost:4000/health"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 36); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
  echo "$OUT" | grep -q '"Status": "Failed"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
