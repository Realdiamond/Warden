#!/usr/bin/env bash
# inspect EC2 Node API layout
# run: 1796969332.445
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { execSync } = require("node:child_process");
const fs = require("node:fs");
function sh(cmd) {
  try { return execSync(cmd, { encoding: "utf8", timeout: 15000 }).trim(); }
  catch (e) { return "ERR: " + String(e.message).slice(0, 200); }
}
const out = {};
out.service_status = sh("systemctl is-active andsv-api; systemctl show andsv-api --property=MainPID,ExecStart 2>/dev/null | head -5");
out.working_dir = sh("systemctl show andsv-api --property=WorkingDirectory 2>/dev/null");
out.env_file = sh("grep -h EnvironmentFile /etc/systemd/system/andsv-api.service 2>/dev/null; ls -la /opt/andsv/ 2>/dev/null | head -20");
out.git = sh("cd /opt/andsv 2>/dev/null && git rev-parse --is-inside-work-tree 2>/dev/null; cd /opt/andsv 2>/dev/null && git log --oneline -2 2>/dev/null; cd /opt/andsv 2>/dev/null && git status --short 2>/dev/null | head -5");
out.node = sh("node --version; ls /opt/andsv/services/api/src/crypto.ts 2>/dev/null; ls /opt/andsv/src/crypto.ts 2>/dev/null; find /opt/andsv -maxdepth 3 -name 'crypto.ts' 2>/dev/null");
console.log("EC2_INSPECT " + JSON.stringify(out, null, 1));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
