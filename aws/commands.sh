#!/usr/bin/env bash
# Bulk import G backup via curl (idempotency re-run, expect inserted=0)
# run: 1796996557.962
set -euo pipefail
cat > /tmp/import-g-file-on-ec2.js <<'EOF_NODE_7F3A'
/**
 * Bulk import of G's Cloudflare backup events into the AWS database.
 *
 * Runs ON the EC2 (i-08b3690e102705963) via the established GitHub
 * Actions -> SSM route, in ONE go. No per-batch GitHub round trips.
 *
 * Replaces the slow 50-event batch copy (copy-g-file-to-aws.py), which
 * stalled at batch 57 because the GitHub push step keeps failing from
 * background sessions. This script does the same INSERT OR IGNORE copy,
 * but locally on the server, in chunks of 2,000 inside short transactions.
 *
 * INPUT: the D1 backup SQL file, expected at /tmp/andsv-export-2026-12-11.sql
 *   on the EC2. RealDiamond uploads it to S3 bucket
 *   andsv-backup-469465348824 first; the SSM command that runs this script
 *   fetches it with `aws s3 cp` before starting node (see the run note at
 *   the bottom). If the file is already in /tmp, the fetch is skipped.
 *   The SQL file is never sent through GitHub or SSM parameters.
 *
 * WHAT IT DOES
 *   1. Loads the SQL dump into a scratch SQLite DB (/tmp/cf-export-ec2.db).
 *      No live D1 reads, no Cloudflare calls at all.
 *   2. Checks the scratch DB holds exactly 55,883 G (Cloudflare) events.
 *      Anything else aborts before touching the live DB.
 *   3. Makes sure the live events table has the content_key column + index
 *      (same as the batch copy's ensure-schema step; no-op if present).
 *   4. INSERT OR IGNOREs every G event from the scratch DB into the live
 *      DB (/opt/andsv/andsv.db), rewriting device_id to G's AWS id,
 *      preserving id, kind, captured_at, received_at, payload, encrypted,
 *      client_id, source, dedup_key, content_key. Payloads copied verbatim
 *      (2-part Worker format); the server already decrypts them with the
 *      Cloudflare key.
 *   5. Reports IMPORT_RESULT {read, inserted, skipped, final_count}.
 *      Re-running is safe: already-copied rows are skipped, inserted = 0.
 *
 * SAFETY
 *   - Read-only toward Cloudflare (nothing), write-only to the AWS DB.
 *   - Short transactions (2,000 rows) + busy_timeout 60s, so the running
 *     API service keeps receiving live events while the import runs.
 *   - Foreign keys on: every inserted row points at G's AWS device row,
 *     which already exists (G enrolled on AWS 2026-12-10).
 *   - No deletes, no key changes, /etc/andsv.env untouched.
 *   - Abort if the scratch DB count is not 55,883, or if disk free is less
 *     than the dump size x2 plus 100 MB.
 *
 * RUN (from the main chat, only after RealDiamond says the file is in S3):
 *   Push this file through the established aws_run route with a commands.sh
 *   that first runs:
 *     aws ssm send-command ... (or, inside the SSM shell:)
 *       aws s3 cp s3://andsv-backup-469465348824/andsv-export-2026-12-11.sql \
 *         /tmp/andsv-export-2026-12-11.sql
 *   then runs: node /tmp/import-g-file-on-ec2.js
 *   and prints the IMPORT_RESULT line.
 *
 * LOCAL TEST (no live calls): set env vars and run with node:
 *   SQL_FILE=.../andsv-export-2026-12-11.sql LIVE_DB=/tmp/test-aws.db \
 *     SCRATCH_DB=/tmp/test-cf-ec2.db node import-g-file-on-ec2.js
 *   See import-g-file-on-ec2.test.md for the expected numbers.
 */

const { DatabaseSync } = require("node:sqlite");
const fs = require("node:fs");

const SQL_FILE = process.env.SQL_FILE || "/tmp/andsv-export-2026-12-11.sql";
const LIVE_DB = process.env.LIVE_DB || "/opt/andsv/andsv.db";
const SCRATCH_DB = process.env.SCRATCH_DB || "/tmp/cf-export-ec2.db";
const G_CF_ID = process.env.G_CF_ID || "a7d858f7-b9d1-4db3-9221-20d9269bcfe0";
const G_AWS_ID = process.env.G_AWS_ID || "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const EXPECTED_G_EVENTS = 55883;
const CHUNK = 2000;

function log(msg) {
  console.log(`[${new Date().toISOString()}] ${msg}`);
}

function fail(msg) {
  console.log("IMPORT_RESULT " + JSON.stringify({ error: msg }));
  process.exit(1);
}

function main() {
  if (!fs.existsSync(SQL_FILE)) {
    fail(`SQL file not on EC2: ${SQL_FILE} (upload to S3 first, then aws s3 cp it here)`);
  }
  const sqlBytes = fs.statSync(SQL_FILE).size;
  const needBytes = sqlBytes * 2 + 100 * 1024 * 1024; // dump + scratch DB + margin
  const free = fs.statfsSync("/tmp").bfree * fs.statfsSync("/tmp").bsize;
  if (free < needBytes) {
    fail(`not enough disk in /tmp: ${(free / 1024 / 1024).toFixed(0)} MB free, need ${(needBytes / 1024 / 1024).toFixed(0)} MB`);
  }
  if (fs.existsSync(SCRATCH_DB)) fs.unlinkSync(SCRATCH_DB);

  log("loading SQL dump into scratch DB (one-time, ~20s)...");
  const scratch = new DatabaseSync(SCRATCH_DB);
  scratch.exec("PRAGMA journal_mode = OFF;");
  scratch.exec("PRAGMA synchronous = OFF;");
  const sql = fs.readFileSync(SQL_FILE, "utf8");
  scratch.exec(sql);
  const n = scratch
    .prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?")
    .get(G_CF_ID).c;
  log(`scratch DB built: ${n} G events`);
  if (n !== EXPECTED_G_EVENTS) {
    scratch.close();
    fail(`unexpected G count in file: ${n} (expected ${EXPECTED_G_EVENTS})`);
  }

  const db = new DatabaseSync(LIVE_DB);
  db.exec("PRAGMA busy_timeout = 60000;");
  db.exec("PRAGMA foreign_keys = ON;");

  // Same schema guard as the batch copy: content_key column + index.
  const cols = db.prepare("SELECT name FROM pragma_table_info('events')").all().map((c) => c.name);
  if (!cols.includes("content_key")) {
    db.exec("ALTER TABLE events ADD COLUMN content_key TEXT");
    log("added content_key column to live events table");
  }
  db.exec(
    "CREATE INDEX IF NOT EXISTS idx_events_content_key" +
      " ON events(device_id, content_key) WHERE content_key IS NOT NULL"
  );

  const before = db.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?").get(G_AWS_ID).c;
  log(`G events on AWS before import: ${before}`);

  db.exec(`ATTACH '${SCRATCH_DB}' AS cf;`);
  const total = scratch.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?").get(G_CF_ID).c;

  let read = 0;
  let inserted = 0;
  let cursorRx = "0000-00-00T00:00:00.000Z";
  let cursorId = "";
  const insertChunk = db.prepare(
    "INSERT OR IGNORE INTO events" +
      " (id, device_id, kind, captured_at, received_at, payload, encrypted," +
      "  client_id, source, dedup_key, content_key)" +
      " SELECT id, ?, kind, captured_at, received_at, payload, encrypted," +
      "  client_id, source, dedup_key, content_key" +
      " FROM cf.events WHERE device_id = ?" +
      " AND (received_at > ? OR (received_at = ? AND id > ?))" +
      " ORDER BY received_at, id LIMIT ?"
  );
  const lastInChunk = db.prepare(
    "SELECT received_at AS rx, id FROM cf.events WHERE device_id = ?" +
      " AND (received_at > ? OR (received_at = ? AND id > ?))" +
      " ORDER BY received_at, id LIMIT 1 OFFSET ?"
  );

  while (read < total) {
    db.exec("BEGIN");
    let chunkInserted;
    try {
      const res = insertChunk.run(G_AWS_ID, G_CF_ID, cursorRx, cursorRx, cursorId, CHUNK);
      chunkInserted = res.changes;
      db.exec("COMMIT");
    } catch (e) {
      try { db.exec("ROLLBACK"); } catch (_) {}
      fail(`chunk insert failed at cursor ${cursorRx} ${cursorId}: ${e.message}`);
    }
    const last = lastInChunk.get(G_CF_ID, cursorRx, cursorRx, cursorId, CHUNK - 1);
    // Rows actually attempted in this chunk: re-count from the scratch side.
    const attempted = Math.min(CHUNK, total - read);
    read += attempted;
    inserted += chunkInserted;
    if (last) {
      cursorRx = last.rx;
      cursorId = last.id;
    }
    log(`chunk: read ${read}/${total}, inserted so far ${inserted}, cursor ${cursorRx}`);
    if (!last) break;
  }

  const after = db.prepare("SELECT COUNT(*) AS c FROM events WHERE device_id = ?").get(G_AWS_ID).c;
  const skipped = read - inserted;
  log(`G events on AWS after import: ${after} (delta ${after - before}, inserted ${inserted})`);
  if (after - before !== inserted) {
    log("WARNING: AWS delta != inserted; live events arrived during the import, check counts");
  }
  db.exec("DETACH cf;");
  scratch.close();
  db.close();
  console.log(
    "IMPORT_RESULT " +
      JSON.stringify({ read, inserted, skipped, before, after, total_file_events: total })
  );
}

main();

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/import-g-file-on-ec2.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","set -e","echo '$B64' | base64 -d > /tmp/import-g-file-on-ec2.js","curl -fL --retry 2 -o /tmp/andsv-export-2026-12-11.sql https://muse.ai/files/1514224838438374/1147988834822639/4yh8ml2uza2ucxdbxn6pu1sr/andsv-export-2026-12-11.sql","[ $(stat -c %s /tmp/andsv-export-2026-12-11.sql) = 69823971 ]","echo \"00c8e0c3cb47b03afd33c0881aa2d10f204b065c556dec7c2ec3512ad9ac57fe  /tmp/andsv-export-2026-12-11.sql\" | sha256sum -c -","node /tmp/import-g-file-on-ec2.js"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 36); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
  echo "$OUT" | grep -q '"Status": "Failed"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
