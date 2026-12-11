#!/usr/bin/env bash
# deploy dual-format decryptJson to EC2
# run: 1796969385.198
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { execSync } = require("node:child_process");
function sh(cmd) {
  try { return execSync(cmd, { encoding: "utf8", timeout: 60000 }).trim(); }
  catch (e) { return "ERR: " + String(e && e.message ? e.message : e).slice(0, 300) + " | out: " + String(e && e.stdout ? e.stdout : "").slice(0, 300); }
}
const out = {};
// Update only crypto.ts (+ test) from origin/andsv, as the andsv user so ownership stays right.
out.fetch = sh("cd /opt/andsv && sudo -u andsv git fetch origin andsv 2>&1 | tail -3");
out.checkout = sh("cd /opt/andsv && sudo -u andsv git checkout origin/andsv -- services/api/src/crypto.ts services/api/test/crypto.test.ts 2>&1 | tail -3");
out.head = sh("cd /opt/andsv && git log --oneline -1 origin/andsv 2>/dev/null; grep -n 'Worker format' /opt/andsv/services/api/src/crypto.ts | head -3");
out.owner = sh("ls -l /opt/andsv/services/api/src/crypto.ts");
// Restart the service to pick up the new code.
out.restart = sh("systemctl restart andsv-api 2>&1; sleep 3; systemctl is-active andsv-api");
out.health = sh("curl -s -m 10 http://127.0.0.1:4000/health 2>/dev/null || curl -s -m 10 https://d1yiq28wlvp26a.cloudfront.net/health 2>/dev/null || echo 'health check n/a'");
console.log("EC2_DEPLOY " + JSON.stringify(out, null, 1));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
