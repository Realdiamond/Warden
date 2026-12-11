#!/usr/bin/env bash
# Check TikTok conversations on AWS (read-only)
# run: 1797007188.210
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const fs = require("node:fs");
const { DatabaseSync } = require("node:sqlite");
const { createDecipheriv } = require("node:crypto");

function loadEnv(p) {
  const out = {};
  for (const line of fs.readFileSync(p, "utf8").split("\n")) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) out[m[1]] = m[2].trim();
  }
  return out;
}
const env = loadEnv("/etc/andsv.env");
const KEY = Buffer.from(env.ANDSV_ENCRYPTION_KEY, "hex");
const KEY_CF = env.ANDSV_ENCRYPTION_KEY_CF
  ? Buffer.from(env.ANDSV_ENCRYPTION_KEY_CF, "hex")
  : null;

function tryDecryptWithKey(blob, key) {
  const parts = blob.split(".");
  if (parts.length === 3) {
    const ivB = parts[0], tagB = parts[1], dataB = parts[2];
    if (!ivB || !tagB || dataB === undefined) throw new Error("malformed ciphertext");
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    d.setAuthTag(Buffer.from(tagB, "base64"));
    const dec = Buffer.concat([d.update(Buffer.from(dataB, "base64")), d.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  if (parts.length === 2) {
    const ivB = parts[0], ctB = parts[1];
    if (!ivB || !ctB) throw new Error("malformed ciphertext");
    const ct = Buffer.from(ctB, "base64");
    if (ct.length < 16) throw new Error("malformed ciphertext");
    const tag = ct.subarray(ct.length - 16);
    const data = ct.subarray(0, ct.length - 16);
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    d.setAuthTag(tag);
    const dec = Buffer.concat([d.update(data), d.final()]);
    return JSON.parse(dec.toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function decryptJson(blob) {
  try {
    return tryDecryptWithKey(blob, KEY);
  } catch (e) {
    if (KEY_CF && e instanceof Error && e.message !== "malformed ciphertext") {
      return tryDecryptWithKey(blob, KEY_CF);
    }
    throw e;
  }
}
function messageName(p) {
  const c = p.conversation;
  if (typeof c === "string" && c) return c;
  const s = p.sender;
  if (typeof s === "string" && s) return s;
  return "Unknown";
}

const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const CUTOFF = "2026-12-08T00:00:00.000Z";
const TIKTOK = "com.zhiliaoapp.musically";
const SCAN_CAP = 50000;

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const rows = db.prepare(
    "SELECT id, kind, captured_at, payload, encrypted FROM events"
    + " WHERE kind = 'message' AND device_id = ?"
    + " ORDER BY captured_at DESC, id DESC"
  ).all(G);

  let decryptFailed = 0, unencrypted = 0, decodedTotal = 0;
  // Decode newest-first, exactly like /cld's backupMessageRows order.
  const decoded = [];
  for (const r of rows) {
    let p;
    try {
      p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
      if (!r.encrypted) unencrypted += 1;
    } catch (e) {
      decryptFailed += 1;
      continue;
    }
    decodedTotal += 1;
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    decoded.push({
      id: r.id, capturedAt: r.captured_at,
      app, name: messageName(p),
      convRaw: typeof p.conversation === "string" ? p.conversation : null,
      sender: typeof p.sender === "string" ? p.sender : "",
      text: typeof p.text === "string" ? p.text : "",
    });
  }

  const backup = decoded.filter((m) => m.capturedAt < CUTOFF);
  const scanned = backup.slice(0, SCAN_CAP); // what /cld actually sees
  const tiktokBackup = backup.filter((m) => m.app === TIKTOK);
  const tiktokAll = decoded.filter((m) => m.app === TIKTOK);
  const tiktokScanned = scanned.filter((m) => m.app === TIKTOK);

  function groupByName(list) {
    const map = {};
    for (const m of list) {
      const k = m.app + "|" + m.name;
      if (!map[k]) map[k] = { app: m.app, name: m.name, count: 0, firstAt: m.capturedAt, lastAt: m.capturedAt };
      map[k].count += 1;
      if (m.capturedAt < map[k].firstAt) map[k].firstAt = m.capturedAt;
      if (m.capturedAt > map[k].lastAt) map[k].lastAt = m.capturedAt;
    }
    return Object.values(map).sort((a, b) => b.lastAt.localeCompare(a.lastAt));
  }

  const tiktokGroupsBackup = groupByName(tiktokBackup);
  const tiktokGroupsScanned = groupByName(tiktokScanned);
  const allGroupsScanned = groupByName(scanned);
  const rankOfVideo = allGroupsScanned.findIndex((g) => g.app === TIKTOK && g.name === "Video") + 1;

  // Raw conversation-field distribution for TikTok backup rows.
  const convFieldCounts = {};
  const senderCounts = {};
  for (const m of tiktokBackup) {
    const cf = m.convRaw === null ? "(missing)" : (m.convRaw === "" ? "(empty)" : m.convRaw);
    convFieldCounts[cf] = (convFieldCounts[cf] || 0) + 1;
    const s = m.sender || "(empty)";
    senderCounts[s] = (senderCounts[s] || 0) + 1;
  }
  const topSenders = Object.entries(senderCounts).sort((a, b) => b[1] - a[1]).slice(0, 10).map(([name, count]) => ({ name, count }));
  const convFields = Object.entries(convFieldCounts).sort((a, b) => b[1] - a[1]).slice(0, 10).map(([value, count]) => ({ value, count }));

  // Sample texts in the Video group, to see what kind of rows these are.
  const videoRows = tiktokBackup.filter((m) => m.name === "Video").slice(0, 5).map((m) => ({
    capturedAt: m.capturedAt, sender: m.sender, text: String(m.text).slice(0, 80),
  }));

  console.log("TIKTOK_RESULT " + JSON.stringify({
    decoded_total_G_messages: decodedTotal,
    decrypt_failed: decryptFailed,
    unencrypted: unencrypted,
    backup_total_messages: backup.length,
    scanned_rows: scanned.length,
    truncated: backup.length > SCAN_CAP,
    excluded_oldest_backup_messages: backup.length - scanned.length,
    tiktok_backup_total: tiktokBackup.length,
    tiktok_overall_total: tiktokAll.length,
    tiktok_in_scanned_set: tiktokScanned.length,
    tiktok_distinct_names_backup: tiktokGroupsBackup.length,
    tiktok_groups_backup: tiktokGroupsBackup.slice(0, 20),
    tiktok_distinct_names_scanned: tiktokGroupsScanned.length,
    tiktok_groups_scanned: tiktokGroupsScanned.slice(0, 20),
    distinct_conversations_in_scanned_set_all_apps: allGroupsScanned.length,
    rank_of_tiktok_video_in_scanned_list: rankOfVideo,
    tiktok_conversation_field_values: convFields,
    tiktok_top_senders: topSenders,
    sample_video_rows: videoRows,
  }));
} catch (e) {
  console.log("TIKTOK_RESULT " + JSON.stringify({ error: String((e && e.message) || e) }));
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
