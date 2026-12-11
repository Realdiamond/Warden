#!/usr/bin/env bash
# Bulk import: check S3 for backup file
# run: 1796996067.364
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { execSync } = require("node:child_process");
const fs = require("node:fs");
const { DatabaseSync } = require("node:sqlite");
function sh(cmd) {
  try { return { ok: true, out: execSync(cmd, { encoding: "utf8", timeout: 60000 }) }; }
  catch (e) { return { ok: false, out: (e.stdout || "").toString(), err: ((e.stderr || "").toString() || String(e.message)).slice(0, 500) }; }
}
const s3head = sh("aws s3api head-object --bucket andsv-backup-469465348824 --key andsv-export-2026-12-11.sql --region eu-north-1");
const s3ls = sh("aws s3 ls s3://andsv-backup-469465348824/ --region eu-north-1");
let dbInfo = {};
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 30000;");
  dbInfo.g_total = db.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?").get("7f98f21c-a5bc-428d-b83a-99849549d4b3").c;
  dbInfo.g_backup_window = db.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND captured_at < '2026-12-08T00:00:00.000Z'").get("7f98f21c-a5bc-428d-b83a-99849549d4b3").c;
  db.close();
} catch (e) { dbInfo.error = String(e.message).slice(0, 300); }
const tmpSql = fs.existsSync("/tmp/andsv-export-2026-12-11.sql") ? fs.statSync("/tmp/andsv-export-2026-12-11.sql").size : null;
const st = fs.statfsSync("/tmp");
console.log("S3_CHECK " + JSON.stringify({ s3head, s3ls, dbInfo, tmp_sql_bytes: tmpSql, tmp_free_mb: Math.floor(st.bfree * st.bsize / 1048576) }));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
