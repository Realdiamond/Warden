#!/usr/bin/env bash
# Test Load more day+app filters live on AWS for G (read-only)
# run: 1797009327.230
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
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(Buffer.from(parts[1], "base64"));
    return JSON.parse(Buffer.concat([d.update(Buffer.from(parts[2], "base64")), d.final()]).toString("utf8"));
  }
  if (parts.length === 2) {
    const ct = Buffer.from(parts[1], "base64");
    if (ct.length < 16) throw new Error("malformed ciphertext");
    const d = createDecipheriv("aes-256-gcm", key, Buffer.from(parts[0], "base64"));
    d.setAuthTag(ct.subarray(ct.length - 16));
    return JSON.parse(Buffer.concat([d.update(ct.subarray(0, ct.length - 16)), d.final()]).toString("utf8"));
  }
  throw new Error("malformed ciphertext");
}
function decryptJson(blob) {
  try { return tryDecryptWithKey(blob, KEY); }
  catch (e) {
    if (KEY_CF && e instanceof Error && e.message !== "malformed ciphertext") return tryDecryptWithKey(blob, KEY_CF);
    throw e;
  }
}

const G = "7f98f21c-a5bc-428d-b83a-99849549d4b3";
const PAGE = 500;
const INITIAL_PAGES = 4;   // dashboard INITIAL_HISTORY_PAGES
const OLDER_PAGES = 4;     // dashboard OLDER_HISTORY_PAGES (one tap)
const WA = "com.whatsapp";
const TT = "com.zhiliaoapp.musically";
const YESTERDAY_FROM = "2026-12-09T23:00:00.000Z"; // Dec 10 00:00 WAT
const LASTMONTH_FROM = "2026-11-10T23:00:00.000Z"; // Nov 11 00:00 WAT

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const out = {};

  // Direct ground-truth counts per source for each range (all apps).
  function sqlCount(source, fromISO) {
    return db.prepare(
      "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = ? AND captured_at >= ?"
    ).get(G, source, fromISO).c;
  }
  out.truth = {
    yesterday: { chat: sqlCount("chat", YESTERDAY_FROM), notification: sqlCount("notification", YESTERDAY_FROM) },
    lastmonth: { chat: sqlCount("chat", LASTMONTH_FROM), notification: sqlCount("notification", LASTMONTH_FROM) },
  };

  // Direct per-app ground truth for Yesterday (decrypt every in-range row).
  function appCounts(fromISO) {
    const rows = db.prepare(
      "SELECT payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND captured_at >= ?"
    ).all(G, fromISO);
    const byApp = {};
    let fail = 0;
    for (const r of rows) {
      let p;
      try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); }
      catch (e) { fail += 1; continue; }
      const a = p.app || "Unknown";
      byApp[a] = (byApp[a] || 0) + 1;
    }
    return { total: rows.length, fail, byApp };
  }
  out.truth.yesterday_by_app = appCounts(YESTERDAY_FROM);

  // --- Simulation of loadHistoryPages, exactly like the dashboard code ---
  // state per source: cursor {before, beforeId} | null, done flag
  const state = {
    chat: { before: null, beforeId: null, done: false, oldestLoaded: null },
    notification: { before: null, beforeId: null, done: false, oldestLoaded: null },
  };

  // One loadHistoryPages call: up to `pages` pages for one source.
  // Returns {cursor, done, rangeDone, added, addedByApp, fetched}.
  function loadPages(source, pages, sinceISO, app) {
    const st = state[source];
    let before = st.before, beforeId = st.beforeId;
    let added = 0, fetched = 0;
    const addedByApp = {};
    let rangeDone = st.done, done = st.done;
    const conds = ["device_id = ?", "kind = 'message'", "source = ?"];
    const baseArgs = [G, source];
    const sql = "SELECT id, captured_at, payload, encrypted FROM events WHERE " + conds.join(" AND ")
      + " AND (captured_at < ? OR (captured_at = ? AND id < ?))"
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    const sqlFirst = "SELECT id, captured_at, payload, encrypted FROM events WHERE " + conds.join(" AND ")
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    for (let i = 0; i < pages; i++) {
      const rows = before
        ? db.prepare(sql).all(...baseArgs, before, before, beforeId)
        : db.prepare(sqlFirst).all(...baseArgs);
      fetched += rows.length;
      for (const r of rows) {
        if (r.captured_at < (st.oldestLoaded || "9999")) st.oldestLoaded = r.captured_at;
        if (sinceISO !== null && r.captured_at < sinceISO) continue;
        let p;
        try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); }
        catch (e) { continue; }
        const a = p.app || "Unknown";
        if (app !== null && a !== app) continue;
        added += 1;
        addedByApp[a] = (addedByApp[a] || 0) + 1;
      }
      if (rows.length < PAGE) { done = true; rangeDone = true; before = null; beforeId = null; break; }
      const oldest = rows[rows.length - 1];
      if (sinceISO !== null && oldest.captured_at < sinceISO) {
        rangeDone = true;
        before = oldest.captured_at; beforeId = oldest.id;
        break;
      }
      before = oldest.captured_at; beforeId = oldest.id;
    }
    st.before = before; st.beforeId = beforeId; st.done = done;
    return { done, rangeDone, added, addedByApp, fetched };
  }

  // Derived "more to load" exactly like the dashboard: server not exhausted AND
  // oldest loaded message not yet older than the filter's first day.
  function moreToLoad(sinceISO) {
    const out2 = {};
    for (const s of ["chat", "notification"]) {
      const st = state[s];
      out2[s] = !st.done && !(sinceISO !== null && st.oldestLoaded !== null && st.oldestLoaded < sinceISO);
    }
    return out2;
  }

  // One "Load more" tap: OLDER_PAGES per source that still has more for the filter.
  // Returns per-source results + totals; app here is the active app for counting.
  function tap(sinceISO, app) {
    const res = {};
    let addedTotal = 0;
    for (const s of ["chat", "notification"]) {
      const st = state[s];
      const rangeDoneNow = st.done || (sinceISO !== null && st.oldestLoaded !== null && st.oldestLoaded < sinceISO);
      if (rangeDoneNow) { res[s] = { skipped: true }; continue; }
      const r = loadPages(s, OLDER_PAGES, sinceISO, app);
      res[s] = { skipped: false, done: r.done, rangeDone: r.rangeDone, added: r.added, fetched: r.fetched };
      addedTotal += r.added;
    }
    return { perSource: res, addedTotal, moreAfter: moreToLoad(sinceISO) };
  }

  // --- The parent's flow ---
  // 1. Open with All days: initial load, 4 pages per source.
  const init = {};
  for (const s of ["chat", "notification"]) {
    init[s] = loadPages(s, INITIAL_PAGES, null, null);
  }
  out.initial_load = init;

  // 2. Pick Yesterday (Dec 10), app = WhatsApp, tap till the end of the list.
  const yTaps = [];
  let yTapCount = 0;
  while (yTapCount < 60) {
    const t = tap(YESTERDAY_FROM, WA);
    yTaps.push(t);
    yTapCount += 1;
    if (!t.moreAfter.chat && !t.moreAfter.notification) break;
  }
  out.yesterday = {
    taps: yTapCount,
    total_added_whatsapp: yTaps.reduce((s, t) => s + t.addedTotal, 0),
    total_fetched: yTaps.reduce((s, t) => s + (t.perSource.chat.fetched || 0) + (t.perSource.notification.fetched || 0), 0),
    oldest_loaded: { chat: state.chat.oldestLoaded, notification: state.notification.oldestLoaded },
    more_after: moreToLoad(YESTERDAY_FROM),
    cursor_after: { chat: state.chat.before, notification: state.notification.before },
    last_tap: yTaps[yTaps.length - 1],
  };
  // One more tap after end-of-list: must add nothing (both sources skipped).
  out.yesterday_extra_tap = tap(YESTERDAY_FROM, WA);

  // 3. Widen to Last month (Nov 11), same app, tap till the end of the list.
  //    First tap must RESUME from the saved cursor (its first fetched row older
  //    than the Yesterday boundary), not restart from the newest.
  const lmFirstBefore = state.chat.before;
  const lmTaps = [];
  let lmTapCount = 0;
  while (lmTapCount < 120) {
    const t = tap(LASTMONTH_FROM, WA);
    lmTaps.push(t);
    lmTapCount += 1;
    if (!t.moreAfter.chat && !t.moreAfter.notification) break;
  }
  out.lastmonth = {
    taps: lmTapCount,
    resumed_from_cursor: lmFirstBefore,
    total_added_whatsapp: lmTaps.reduce((s, t) => s + t.addedTotal, 0),
    total_fetched: lmTaps.reduce((s, t) => s + (t.perSource.chat.fetched || 0) + (t.perSource.notification.fetched || 0), 0),
    oldest_loaded: { chat: state.chat.oldestLoaded, notification: state.notification.oldestLoaded },
    more_after: moreToLoad(LASTMONTH_FROM),
    last_tap: lmTaps[lmTaps.length - 1],
  };
  out.lastmonth_extra_tap = tap(LASTMONTH_FROM, WA);

  // 4. Widen to All days, tap 5 more times: must keep loading (no filter stop).
  const adTaps = [];
  for (let i = 0; i < 5; i++) adTaps.push(tap(null, WA));
  out.alldays = {
    taps: 5,
    total_added_whatsapp: adTaps.reduce((s, t) => s + t.addedTotal, 0),
    total_fetched: adTaps.reduce((s, t) => s + (t.perSource.chat.fetched || 0) + (t.perSource.notification.fetched || 0), 0),
    more_after: moreToLoad(null),
    last_tap: adTaps[adTaps.length - 1],
  };

  // 5. App check on Yesterday's range: recount per-app added over the whole
  //    Yesterday simulation (initial load was all-apps; taps counted WhatsApp
  //    only). Re-run a clean Yesterday pass counting TikTok to show the note
  //    counting follows the chosen app.
  const st2 = { chat: { before: null, beforeId: null, done: false, oldestLoaded: null },
                notification: { before: null, beforeId: null, done: false, oldestLoaded: null } };
  // (reuse loadPages with a swapped state object by temporarily replacing)
  const saved = state.chat; // keep references simple: run a fresh inline pass
  function loadPagesFresh(st, source, pages, sinceISO, app) {
    let before = st.before, beforeId = st.beforeId;
    let added = 0, fetched = 0;
    const baseArgs = [G, source];
    const sql = "SELECT id, captured_at, payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND source = ?"
      + " AND (captured_at < ? OR (captured_at = ? AND id < ?)) ORDER BY captured_at DESC, id DESC LIMIT 500";
    const sqlFirst = "SELECT id, captured_at, payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND source = ? ORDER BY captured_at DESC, id DESC LIMIT 500";
    for (let i = 0; i < pages; i++) {
      const rows = before ? db.prepare(sql).all(...baseArgs, before, before, beforeId) : db.prepare(sqlFirst).all(...baseArgs);
      fetched += rows.length;
      for (const r of rows) {
        if (r.captured_at < (st.oldestLoaded || "9999")) st.oldestLoaded = r.captured_at;
        if (sinceISO !== null && r.captured_at < sinceISO) continue;
        let p;
        try { p = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload); }
        catch (e) { continue; }
        if (app !== null && (p.app || "Unknown") !== app) continue;
        added += 1;
      }
      if (rows.length < PAGE) { st.done = true; break; }
      const oldest = rows[rows.length - 1];
      if (sinceISO !== null && oldest.captured_at < sinceISO) { before = oldest.captured_at; beforeId = oldest.id; break; }
      before = oldest.captured_at; beforeId = oldest.id;
    }
    st.before = before; st.beforeId = beforeId;
    return { added, fetched };
  }
  let ttAdded = 0, ttFetched = 0, ttPages = 0;
  for (const s of ["chat", "notification"]) {
    const st = st2[s];
    let guard = 0;
    while (!st.done && !(st.oldestLoaded !== null && st.oldestLoaded < YESTERDAY_FROM) && guard < 60) {
      const r = loadPagesFresh(st, s, OLDER_PAGES, YESTERDAY_FROM, TT);
      ttAdded += r.added; ttFetched += r.fetched; ttPages += OLDER_PAGES; guard += 1;
    }
  }
  out.app_check_tiktok_yesterday = { added: ttAdded, fetched: ttFetched, truth_tiktok: out.truth.yesterday_by_app.byApp[TT] || 0 };
  out.app_check_whatsapp_yesterday_truth = out.truth.yesterday_by_app.byApp[WA] || 0;

  console.log("LOADMORE_TEST " + JSON.stringify(out));
} catch (e) {
  console.log("LOADMORE_TEST " + JSON.stringify({ error: String((e && e.message) || e) }));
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
