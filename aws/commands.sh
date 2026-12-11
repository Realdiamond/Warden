#!/usr/bin/env bash
# check AWS keys present
# run: 1796970375.591
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const fs = require("node:fs");
try {
  const text = fs.readFileSync("/etc/andsv.env", "utf8");
  const out = {};
  for (const line of text.split("\n")) {
    const m = line.match(/^(ANDSV_JWT_SECRET|ANDSV_ENCRYPTION_KEY)\s*=\s*(.+)\s*$/);
    if (m) out[m[1]] = m[2].trim();
  }
  // Return only whether each key was found and its length, NOT the values (they go in result.txt which is committed to GitHub).
  // Instead, write the keys to a file on the EC2 that we will fetch differently.
  // For now, report presence only.
  console.log("AWS_KEYS_PRESENT " + JSON.stringify({
    jwt_found: !!out.ANDSV_JWT_SECRET,
    jwt_len: out.ANDSV_JWT_SECRET ? out.ANDSV_JWT_SECRET.length : 0,
    enc_found: !!out.ANDSV_ENCRYPTION_KEY,
    enc_len: out.ANDSV_ENCRYPTION_KEY ? out.ANDSV_ENCRYPTION_KEY.length : 0,
    enc_is_hex64: out.ANDSV_ENCRYPTION_KEY ? /^[0-9a-fA-F]{64}$/.test(out.ANDSV_ENCRYPTION_KEY) : false
  }));
} catch (e) {
  console.log("AWS_KEYS_ERROR " + String(e && e.message ? e.message : e).slice(0, 200));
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
