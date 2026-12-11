#!/usr/bin/env bash
# check env file writability
# run: 1796969996.137
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { execSync } = require("node:child_process");
function sh(cmd) {
  try { return execSync(cmd, { encoding: "utf8", timeout: 30000 }).trim(); }
  catch (e) { return "ERR: " + String(e && e.message ? e.message : e).slice(0, 200); }
}
const out = {};
out.envFile = sh("ls -l /etc/andsv.env");
out.serviceUser = sh("grep -E '^User=' /etc/systemd/system/andsv-api.service; ps -o user= -p $(systemctl show -p MainPID --value andsv-api) 2>/dev/null || echo 'ps n/a'");
out.canWrite = sh("sudo -u andsv test -w /etc/andsv.env && echo 'andsv CAN write' || echo 'andsv CANNOT write'");
out.envDir = sh("ls -ld /etc/ | head -1");
console.log("CHECK_ENV " + JSON.stringify(out, null, 1));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
