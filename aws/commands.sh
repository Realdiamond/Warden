#!/usr/bin/env bash
# Test Load all (auto-load) day+app filters live on AWS for G (read-only)
# run: 1797063946.014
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
const INITIAL_PAGES = 4;
const OLDER_PAGES = 4;
const LOAD_ALL_PAGES = 200; // dashboard LOAD_ALL_MSG_PAGES (100,000/source)
const WA = "com.whatsapp";
const YESTERDAY_FROM = "2026-12-09T23:00:00.000Z"; // Dec 10 00:00 WAT

try {
  const db = new DatabaseSync("/opt/andsv/andsv.db");
  db.exec("PRAGMA busy_timeout = 60000;");
  const out = {};

  function sqlCount(source, fromISO) {
    const q = fromISO
      ? "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = ? AND captured_at >= ?"
      : "SELECT COUNT(*) AS c FROM events WHERE device_id = ? AND kind = 'message' AND source = ?";
    const args = fromISO ? [G, source, fromISO] : [G, source];
    return db.prepare(q).get(...args).c;
  }
  out.truth = {
    yesterday: { chat: sqlCount("chat", YESTERDAY_FROM), notification: sqlCount("notification", YESTERDAY_FROM) },
    alldays: { chat: sqlCount("chat", null), notification: sqlCount("notification", null) },
  };

  // Direct per-app ground truth: decrypt every in-range message row once.
  function appCounts(fromISO) {
    const q = fromISO
      ? "SELECT payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND captured_at >= ?"
      : "SELECT payload, encrypted FROM events WHERE device_id = ? AND kind = 'message'";
    const args = fromISO ? [G, fromISO] : [G];
    const rows = db.prepare(q).all(...args);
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
  out.truth.alldays_by_app = appCounts(null);

  // --- Simulation of loadHistoryPages, exactly like the dashboard code ---
  let state = {
    chat: { before: null, beforeId: null, done: false, oldestLoaded: null },
    notification: { before: null, beforeId: null, done: false, oldestLoaded: null },
  };
  function freshState() {
    state = {
      chat: { before: null, beforeId: null, done: false, oldestLoaded: null },
      notification: { before: null, beforeId: null, done: false, oldestLoaded: null },
    };
  }

  function loadPages(source, pages, sinceISO, app) {
    const st = state[source];
    let before = st.before, beforeId = st.beforeId;
    let added = 0, fetched = 0;
    const addedByApp = {};
    let rangeDone = st.done, done = st.done;
    let firstFetched = null, lastFetched = null;
    const baseArgs = [G, source];
    const sql = "SELECT id, captured_at, payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND source = ?"
      + " AND (captured_at < ? OR (captured_at = ? AND id < ?))"
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    const sqlFirst = "SELECT id, captured_at, payload, encrypted FROM events WHERE device_id = ? AND kind = 'message' AND source = ?"
      + " ORDER BY captured_at DESC, id DESC LIMIT 500";
    for (let i = 0; i < pages; i++) {
      const rows = before
        ? db.prepare(sql).all(...baseArgs, before, before, beforeId)
        : db.prepare(sqlFirst).all(...baseArgs);
      fetched += rows.length;
      if (rows.length && !firstFetched) firstFetched = rows[0].captured_at;
      if (rows.length) lastFetched = rows[rows.length - 1].captured_at;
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
    return { done, rangeDone, added, addedByApp, fetched, firstFetched, lastFetched };
  }

  function moreToLoad(sinceISO) {
    const o = {};
    for (const s of ["chat", "notification"]) {
      const st = state[s];
      o[s] = !st.done && !(sinceISO !== null && st.oldestLoaded !== null && st.oldestLoaded < sinceISO);
    }
    return o;
  }

  // One "Load more" tap: OLDER_PAGES per source that still has more.
  function tap(sinceISO, app) {
    const res = {};
    let addedTotal = 0;
    for (const s of ["chat", "notification"]) {
      const st = state[s];
      const rangeDoneNow = st.done || (sinceISO !== null && st.oldestLoaded !== null && st.oldestLoaded < sinceISO);
      if (rangeDoneNow) { res[s] = { skipped: true }; continue; }
      const r = loadPages(s, OLDER_PAGES, sinceISO, app);
      res[s] = { skipped: false, done: r.done, rangeDone: r.rangeDone, added: r.added, fetched: r.fetched, firstFetched: r.firstFetched };
      addedTotal += r.added;
    }
    return { perSource: res, addedTotal, moreAfter: moreToLoad(sinceISO) };
  }

  // The auto-load loop: repeat taps until the end of the list (or the cap).
  function autoLoad(sinceISO, app, maxTaps) {
    const taps = [];
    let n = 0;
    while (n < maxTaps) {
      const t = tap(sinceISO, app);
      taps.push(t);
      n += 1;
      if (!t.moreAfter.chat && !t.moreAfter.notification) break;
    }
    const last = taps[taps.length - 1];
    return {
      taps: n,
      totalAdded: taps.reduce((s, t) => s + t.addedTotal, 0),
      totalFetched: taps.reduce((s, t) => s + (t.perSource.chat.fetched || 0) + (t.perSource.notification.fetched || 0), 0),
      moreAfter: last.moreAfter,
      stoppedAtCap: n >= maxTaps && (last.moreAfter.chat || last.moreAfter.notification),
      firstTapFirstFetched: taps[0] && taps[0].perSource.chat.firstFetched,
    };
  }

  // --- Phase 1: Yesterday (Dec 10), WhatsApp, auto-load to the end ---
  // Initial load with the phase's filter (as the dashboard does on open),
  // then the auto-load loop. Total must reconcile exactly to ground truth.
  freshState();
  const init1 = {};
  let init1Wa = 0;
  for (const s of ["chat", "notification"]) {
    init1[s] = loadPages(s, INITIAL_PAGES, YESTERDAY_FROM, WA);
    init1Wa += init1[s].added;
  }
  const y = autoLoad(YESTERDAY_FROM, WA, 100);
  const yTotal = init1Wa + y.totalAdded;
  out.phase1_yesterday_whatsapp_autoload = {
    taps: y.taps,
    addedByInitialLoad: init1Wa,
    totalAddedByTaps: y.totalAdded,
    totalLoaded: yTotal,
    totalFetchedByTaps: y.totalFetched,
    moreAfter: y.moreAfter,
    stoppedAtCap: y.stoppedAtCap,
    truth_whatsapp_yesterday: out.truth.yesterday_by_app.byApp[WA] || 0,
    truth_total_yesterday: out.truth.yesterday_by_app.total,
    reconciles_exactly: yTotal === (out.truth.yesterday_by_app.byApp[WA] || 0),
  };
  // Extra tap after the end: must add nothing.
  out.phase1_extra_tap = tap(YESTERDAY_FROM, WA);

  // --- Phase 2: All days, WhatsApp, Load-everything cap handover ---
  freshState();
  // Phase 2a: "Load everything" — 200 pages/source, i.e. the 100,000 cap.
  const cap = {};
  let capWa = 0, capFetched = 0;
  for (const s of ["chat", "notification"]) {
    cap[s] = loadPages(s, LOAD_ALL_PAGES, null, WA);
    capWa += cap[s].added;
    capFetched += cap[s].fetched;
  }
  out.phase2a_load_everything_cap = {
    added_whatsapp: capWa,
    fetched: capFetched,
    chat_done: cap.chat.done,
    chat_last_fetched: cap.chat.lastFetched,
    notif_done: cap.notification.done,
    cursor_chat_before: state.chat.before,
  };
  // Phase 2b: auto-load carries on from the saved cursor to the end.
  const b = autoLoad(null, WA, 200);
  out.phase2b_autoload_after_cap = {
    taps: b.taps,
    totalAdded: b.totalAdded,
    totalFetched: b.totalFetched,
    moreAfter: b.moreAfter,
    stoppedAtCap: b.stoppedAtCap,
    firstFetchedChat: b.firstTapFirstFetched,
    cap_last_fetched_chat: cap.chat.lastFetched,
    continues_older_than_cap: b.firstTapFirstFetched && cap.chat.lastFetched
      ? b.firstTapFirstFetched < cap.chat.lastFetched : null,
  };
  out.phase2_total_whatsapp = capWa + b.totalAdded;
  out.phase2_truth_whatsapp_alldays = out.truth.alldays_by_app.byApp[WA] || 0;
  out.phase2_truth_total_alldays = out.truth.alldays_by_app.total;
  out.phase2_extra_tap = tap(null, WA);

  console.log("AUTOLOAD_TEST " + JSON.stringify(out));
} catch (e) {
  console.log("AUTOLOAD_TEST " + JSON.stringify({ error: String((e && e.message) || e) }));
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
