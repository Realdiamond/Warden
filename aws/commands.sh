#!/usr/bin/env bash
# Odk Dec12: decrypt G delta, find odk_official1
# run: 1797063317.699
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const { execFileSync } = require("node:child_process");
const { createDecipheriv } = require("node:crypto");

const URL = "https://muse.ai/files/1514224838438374/1952948502781305/dtopxhhvtj9tw2q9aw4o68q4/odk-delta-dec12-g.json";
const FILE = "/tmp/odk-delta-dec12-g.json";

function loadEnv(p) {
  const out = {};
  for (const line of fs.readFileSync(p, "utf8").split("\n")) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) out[m[1]] = m[2].trim();
  }
  return out;
}
const env = loadEnv("/etc/andsv.env");
if (!env.ANDSV_ENCRYPTION_KEY_CF) {
  console.log("ODK_DELTA_RESULT " + JSON.stringify({ error: "no Cloudflare key on EC2" }));
  process.exit(1);
}
const KEY_CF = Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex");

function decryptCf(blob) {
  const parts = blob.split(".");
  if (parts.length !== 2) throw new Error("malformed ciphertext");
  const ct = Buffer.from(parts[1], "base64");
  if (ct.length < 16) throw new Error("malformed ciphertext");
  const tag = ct.subarray(ct.length - 16);
  const data = ct.subarray(0, ct.length - 16);
  const d = createDecipheriv("aes-256-gcm", KEY_CF, Buffer.from(parts[0], "base64"));
  d.setAuthTag(tag);
  return JSON.parse(Buffer.concat([d.update(data), d.final()]).toString("utf8"));
}

try {
  execFileSync("curl", ["-fsSL", URL, "-o", FILE], { stdio: "pipe" });
  const rows = JSON.parse(fs.readFileSync(FILE, "utf8"));
  let scanned = 0, fail = 0;
  const odk = [];
  let latestCaptured = null, latestReceived = null;
  for (const r of rows) {
    scanned += 1;
    if (!latestCaptured || r.captured_at > latestCaptured) latestCaptured = r.captured_at;
    if (!latestReceived || r.received_at > latestReceived) latestReceived = r.received_at;
    let p;
    try {
      p = r.encrypted ? decryptCf(r.payload) : JSON.parse(r.payload);
    } catch (e) { fail += 1; continue; }
    if (!p || typeof p !== "object") continue;
    const conv = typeof p.conversation === "string" ? p.conversation : "";
    const app = typeof p.app === "string" ? p.app : "";
    if (app === "com.zhiliaoapp.musically" && conv === "odk_official1") {
      odk.push({
        t: r.captured_at,
        received: r.received_at,
        s: typeof p.sender === "string" ? p.sender : "",
        d: typeof p.direction === "string" ? p.direction : "",
        x: typeof p.text === "string" ? p.text : "",
      });
    }
  }
  odk.sort((a, b) => (a.t < b.t ? -1 : a.t > b.t ? 1 : 0));
  console.log("ODK_DELTA_RESULT " + JSON.stringify({
    scanned_messages: scanned,
    decrypt_failed: fail,
    odk_official1_new: odk.length,
    odk_official1_messages: odk,
    latest_captured: latestCaptured,
    latest_received: latestReceived,
  }));
} catch (e) {
  console.log("ODK_DELTA_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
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
