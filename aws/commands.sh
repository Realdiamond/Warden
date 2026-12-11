#!/usr/bin/env bash
# test copied messages decrypt with CF key
# run: 1796984830.413
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { DatabaseSync } = require("node:sqlite");
// Use the server's own decryptJson (dual-key) by importing the TS file via strip-types.
// Node 22 with --experimental-strip-types can import .ts directly.
async function main() {
  const { decryptJson } = await import("/opt/andsv/services/api/src/crypto.ts");
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const AWS_G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
  const rows = db.prepare(
    "SELECT id, kind, received_at, payload FROM events WHERE device_id = ? AND encrypted = 1 AND kind = 'message' ORDER BY received_at, id LIMIT 2"
  ).all(AWS_G);
  const out = { total_checked: rows.length, results: [] };
  for (const r of rows) {
    const entry = { id: r.id, received_at: r.received_at, parts: String(r.payload).split(".").length };
    try {
      const v = decryptJson(String(r.payload));
      entry.decrypt = "OK";
      entry.snippet = JSON.stringify(v).slice(0, 120);
    } catch (e) {
      entry.decrypt = "FAILED: " + String(e && e.message ? e.message : e).slice(0, 100);
    }
    out.results.push(entry);
  }
  // Also check env has CF key (length only).
  const fs = require("node:fs");
  try {
    const env = fs.readFileSync("/etc/andsv.env", "utf8");
    const m = env.match(/^ANDSV_ENCRYPTION_KEY_CF=([0-9a-fA-F]{64})\s*$/m);
    out.cfKeyInEnv = m ? "present, 64 hex" : "NOT present or not 64 hex";
  } catch (e) {
    out.cfKeyInEnv = "cannot read env: " + String(e.message).slice(0, 100);
  }
  console.log("CF_DECRYPT_TEST " + JSON.stringify(out, null, 1));
}
main().catch(e => console.log("CF_DECRYPT_TEST error: " + String(e && e.message ? e.message : e).slice(0, 300)));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
