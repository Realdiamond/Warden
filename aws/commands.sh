#!/usr/bin/env bash
# test copied messages decrypt CF key v2
# run: 1796984881.938
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");
const fs = require("node:fs");
function getKey(name) {
  try {
    const env = fs.readFileSync("/etc/andsv.env", "utf8");
    const m = env.match(new RegExp("^" + name + "=([0-9a-fA-F]{64})\\s*$", "m"));
    return m ? m[1] : null;
  } catch (e) { return null; }
}
const awsKey = getKey("ANDSV_ENCRYPTION_KEY");
const cfKey = getKey("ANDSV_ENCRYPTION_KEY_CF");
function tryDecrypt(blob, keyHex) {
  if (!keyHex) return { ok: false, error: "no key" };
  const KEY = Buffer.from(keyHex, "hex");
  const parts = blob.split(".");
  try {
    if (parts.length === 3) {
      const [ivB, tagB, dataB] = parts;
      const d = createDecipheriv("aes-256-gcm", KEY, Buffer.from(ivB, "base64"));
      d.setAuthTag(Buffer.from(tagB, "base64"));
      const dec = Buffer.concat([d.update(Buffer.from(dataB, "base64")), d.final()]);
      return { ok: true, value: JSON.parse(dec.toString("utf8")) };
    }
    if (parts.length === 2) {
      const [ivB, ctB] = parts;
      const ct = Buffer.from(ctB, "base64");
      const tag = ct.subarray(ct.length - 16);
      const data = ct.subarray(0, ct.length - 16);
      const d = createDecipheriv("aes-256-gcm", KEY, Buffer.from(ivB, "base64"));
      d.setAuthTag(tag);
      const dec = Buffer.concat([d.update(data), d.final()]);
      return { ok: true, value: JSON.parse(dec.toString("utf8")) };
    }
    return { ok: false, error: "malformed" };
  } catch (e) {
    return { ok: false, error: String(e && e.message ? e.message : e).slice(0, 80) };
  }
}
const db = new DatabaseSync("/opt/andsv/andsv.db");
db.exec("PRAGMA busy_timeout = 60000;");
const AWS_G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const rows = db.prepare(
  "SELECT id, kind, received_at, payload FROM events WHERE device_id = ? AND encrypted = 1 AND kind = 'message' ORDER BY received_at, id LIMIT 2"
).all(AWS_G);
const out = {
  awsKeyPresent: !!awsKey,
  cfKeyPresent: !!cfKey,
  cfKeyLen: cfKey ? cfKey.length : 0,
  total_checked: rows.length,
  results: []
};
for (const r of rows) {
  const entry = { id: r.id, received_at: r.received_at, parts: String(r.payload).split(".").length };
  const a = tryDecrypt(String(r.payload), awsKey);
  if (a.ok) {
    entry.decrypt = "OK with AWS key";
    entry.snippet = JSON.stringify(a.value).slice(0, 120);
  } else {
    const c = tryDecrypt(String(r.payload), cfKey);
    if (c.ok) {
      entry.decrypt = "OK with CF key";
      entry.snippet = JSON.stringify(c.value).slice(0, 120);
    } else {
      entry.decrypt = "FAILED with both keys. AWS: " + a.error + " | CF: " + c.error;
    }
  }
  out.results.push(entry);
}
console.log("CF_DECRYPT_TEST " + JSON.stringify(out, null, 1));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
