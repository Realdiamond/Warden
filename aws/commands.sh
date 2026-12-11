#!/usr/bin/env bash
# verify copied messages decrypt (dual-format)
# run: 1796969489.960
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");
const fs = require("node:fs");
// Load the server's own decryptJson by importing the (TS-stripped) source via node --experimental-strip-types is not available here;
// replicate the new dual-format logic exactly as deployed in services/api/src/crypto.ts.
let keyHex = process.env.ANDSV_ENCRYPTION_KEY || "";
if (!keyHex) {
  const candidates = ["/etc/andsv.env", "/opt/andsv/.env"];
  try {
    const unit = fs.readFileSync("/etc/systemd/system/andsv-api.service", "utf8");
    const m = unit.match(/EnvironmentFile=\s*(\S+)/);
    if (m) candidates.unshift(m[1]);
  } catch (e) {}
  for (const p of candidates) {
    try {
      const text = fs.readFileSync(p, "utf8");
      const mm = text.match(/^ANDSV_ENCRYPTION_KEY\s*=\s*([0-9a-fA-F]{64})\s*$/m);
      if (mm) { keyHex = mm[1]; break; }
    } catch (e) {}
  }
}
function decryptJson(blob) {
  const KEY = Buffer.from(keyHex, "hex");
  const parts = blob.split(".");
  if (parts.length === 3) {
    const [ivB, tagB, dataB] = parts;
    const decipher = createDecipheriv("aes-256-gcm", KEY, Buffer.from(ivB, "base64"));
    decipher.setAuthTag(Buffer.from(tagB, "base64"));
    const dec = Buffer.concat([decipher.update(Buffer.from(dataB, "base64")), decipher.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  if (parts.length === 2) {
    const [ivB, ctB] = parts;
    const ct = Buffer.from(ctB, "base64");
    const tag = ct.subarray(ct.length - 16);
    const data = ct.subarray(0, ct.length - 16);
    const decipher = createDecipheriv("aes-256-gcm", KEY, Buffer.from(ivB, "base64"));
    decipher.setAuthTag(tag);
    const dec = Buffer.concat([decipher.update(data), decipher.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
const AWS_G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const rows = db.prepare(
  "SELECT id, kind, received_at, payload FROM events WHERE device_id = ? AND encrypted = 1 AND kind = 'message' ORDER BY received_at, id LIMIT 3"
).all(AWS_G);
const out = { total_checked: rows.length, results: [] };
for (const r of rows) {
  const entry = { id: r.id, kind: r.kind, received_at: r.received_at };
  try {
    const v = decryptJson(String(r.payload));
    entry.decrypt = "OK";
    entry.snippet = JSON.stringify(v).slice(0, 150);
  } catch (e) {
    entry.decrypt = "FAILED: " + String(e && e.message ? e.message : e).slice(0, 100);
  }
  out.results.push(entry);
}
console.log("DECRYPT_TEST " + JSON.stringify(out));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
