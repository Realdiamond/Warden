#!/usr/bin/env bash
# Search Cloudflare export for odk: preflight
# run: 1797020789.930
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const sql = "/tmp/andsv-export-2026-12-11.sql";
const scratchOld = "/tmp/cf-export-ec2.db";
const st = fs.statfsSync("/tmp");
console.log("PREFLIGHT " + JSON.stringify({
  sql_exists: fs.existsSync(sql),
  sql_bytes: fs.existsSync(sql) ? fs.statSync(sql).size : null,
  scratch_old_exists: fs.existsSync(scratchOld),
  scratch_old_bytes: fs.existsSync(scratchOld) ? fs.statSync(scratchOld).size : null,
  tmp_free_mb: Math.floor(st.bfree * st.bsize / 1048576),
}));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
