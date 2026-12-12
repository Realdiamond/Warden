#!/usr/bin/env bash
# AWS TikTok Odk: fetch threads slice 14/14
# run: 1797059912.426
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const FILE = "/tmp/odk-aws-threads-full.b64";
const INDEX = 13;
const CHARS = 18000;
try {
  const b64 = fs.readFileSync(FILE, "utf8");
  const total = Math.ceil(b64.length / CHARS);
  const data = b64.slice(INDEX * CHARS, (INDEX + 1) * CHARS);
  console.log("SLICE_RESULT " + JSON.stringify({ index: INDEX, total: total, chars: data.length, data: data }));
} catch (e) {
  console.log("SLICE_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
  process.exit(1);
}

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
