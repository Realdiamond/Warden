#!/usr/bin/env bash
# verify dual-key live
# run: 1796972385.007
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { execSync } = require("node:child_process");
function sh(cmd) {
  try { return execSync(cmd, { encoding: "utf8", timeout: 30000 }).trim(); }
  catch (e) { return "ERR: " + String(e && e.message ? e.message : e).slice(0, 200); }
}
const out = {};
out.cryptoHasCf = sh("grep -c 'KEY_CF' /opt/andsv/services/api/src/crypto.ts 2>/dev/null; grep -c 'encryptionKeyHexCf' /opt/andsv/services/api/src/config.ts 2>/dev/null");
out.service = sh("systemctl is-active andsv-api");
out.health = sh("curl -s -m 10 http://127.0.0.1:4000/health 2>/dev/null || echo 'health n/a'");
out.envCf = sh("grep -c '^ANDSV_ENCRYPTION_KEY_CF=' /etc/andsv.env 2>/dev/null");
console.log("VERIFY_LIVE " + JSON.stringify(out, null, 1));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
