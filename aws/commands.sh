#!/usr/bin/env bash
# Find All-days chat cutoff for G (read-only)
# run: 1797008106.726
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { DatabaseSync } = require("node:sqlite");
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
  const out = {};
  out.chat_total = db.prepare(
    "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat'"
  ).get(G).c;
  // Per Lagos day, chat messages only.
  out.chat_by_lagos_day = db.prepare(
    "SELECT date(captured_at, '+1 hour') AS d, COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' GROUP BY d ORDER BY d"
  ).all(G).map((r) => ({ date: r.d, count: r.c }));
  // The 100,000th newest chat message: the All-days loader stops after
  // fetching exactly 100,000 chat rows (200 pages x 500).
  const row = db.prepare(
    "SELECT captured_at FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' ORDER BY captured_at DESC, id DESC LIMIT 1 OFFSET 99999"
  ).get(G);
  out.cutoff_100k = row ? row.captured_at : null;
  out.chat_older_than_cutoff = row ? db.prepare(
    "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' AND (captured_at < ? OR (captured_at = ? AND id < ?))"
  ).get(G, row.captured_at, row.captured_at, "").c : 0;
  // Newest chat message overall (to confirm how fresh the data is).
  out.newest_chat = db.prepare(
    "SELECT captured_at FROM events WHERE device_id = ? AND kind = 'message' AND source = 'chat' ORDER BY captured_at DESC, id DESC LIMIT 1"
  ).get(G).captured_at;
  console.log("CUTOFF " + JSON.stringify(out));
} catch (e) {
  console.log("CUTOFF " + JSON.stringify({ error: String((e && e.message) || e) }));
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
