#!/usr/bin/env bash
# decrypt test v4: message kinds
# run: 1796969104.802
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");
const fs = require("node:fs");
let keyHex = process.env.ANDSV_ENCRYPTION_KEY || "";
let keySource = "env";
if (!keyHex) {
  const candidates = [];
  try {
    const unit = fs.readFileSync("/etc/systemd/system/andsv-api.service", "utf8");
    const m = unit.match(/EnvironmentFile=\s*(\S+)/);
    if (m) candidates.push(m[1]);
  } catch (e) {}
  candidates.push("/opt/andsv/.env", "/opt/andsv/env", "/etc/andsv/.env", "/etc/andsv.env");
  for (const p of candidates) {
    try {
      const text = fs.readFileSync(p, "utf8");
      const mm = text.match(/^ANDSV_ENCRYPTION_KEY\s*=\s*([0-9a-fA-F]{64})\s*$/m);
      if (mm) { keyHex = mm[1]; keySource = p; break; }
    } catch (e) {}
  }
}
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
const AWS_G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
// What kinds of encrypted events exist for G?
const kinds = db.prepare(
  "SELECT kind, COUNT(*) AS c FROM events WHERE device_id = ? AND encrypted = 1 GROUP BY kind ORDER BY c DESC"
).all(AWS_G);
// Pick 2 encrypted MESSAGE-type events (not calls) and inspect structure only.
const msgs = db.prepare(
  "SELECT id, kind, received_at, payload FROM events WHERE device_id = ? AND encrypted = 1 AND kind != 'call' ORDER BY received_at, id LIMIT 2"
).all(AWS_G);
const out = { kinds: kinds, key_source: keySource, key_len: keyHex.length, msg_tests: [] };
const KEY = keyHex && keyHex.length === 64 ? Buffer.from(keyHex, "hex") : null;
for (const r of msgs) {
  const p = String(r.payload);
  const entry = { id: r.id, kind: r.kind, received_at: r.received_at, payload_len: p.length, dot_count: (p.match(/\./g) || []).length, first_20: p.slice(0, 20) };
  if (KEY) {
    try {
      const parts = p.split(".");
      if (parts.length !== 3) throw new Error("parts=" + parts.length);
      const [ivB, tagB, dataB] = parts;
      const decipher = createDecipheriv("aes-256-gcm", KEY, Buffer.from(ivB, "base64"));
      decipher.setAuthTag(Buffer.from(tagB, "base64"));
      const dec = Buffer.concat([decipher.update(Buffer.from(dataB, "base64")), decipher.final()]);
      entry.decrypt = "OK";
      entry.snippet = dec.toString("utf8").slice(0, 150);
    } catch (e) {
      entry.decrypt = "FAILED: " + String(e && e.message ? e.message : e).slice(0, 100);
    }
  }
  out.msg_tests.push(entry);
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
