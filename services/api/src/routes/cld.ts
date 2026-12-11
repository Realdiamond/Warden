import type { FastifyInstance } from "fastify";
import { z } from "zod";
import { db } from "../db.ts";
import { requireAccount } from "../auth.ts";
import { decryptJson } from "../crypto.ts";

// /cld is RealDiamond's separate view of the Cloudflare backup data.
//
// The backup is G's Cloudflare history, copied to this AWS server. It is the
// window captured before 2026-12-08: Cloudflare held Dec 2-7, while the live
// AWS stream is the Dec 8-and-later captures. This page shows only the backup
// window, so it never mixes the two, and it never writes anything.
//
// It looks and works like the main dashboard's chat view: a conversation list
// on the left, grouped by app + conversation name, and clicking one opens the
// whole thread, oldest message first, decrypted as text. It has the same two
// searches as the main dashboard: a box above the list that searches names
// and loaded message text, and a box inside an open conversation that filters
// that thread.
//
// Data is read-only and requires the parent's account login: the page shell is
// public like the dashboard shell, but /cld/data, /cld/conversations and
// /cld/conversation need a Bearer token from POST /v1/sessions. Decryption
// reuses the server's decryptJson, which tries the AWS key first and falls
// back to the Cloudflare key for copied payloads.
//
// This page is temporary: it exists only so RealDiamond can check the backup
// messages, and it will be deleted when he is done.
const BACKUP_CUTOFF = "2026-12-08T00:00:00.000Z";

// Upper bound on how many backup message rows one request will decrypt, so a
// single page load cannot scan without limit. The backup is at most ~56k
// events, so this cap is above the whole backup window.
const SCAN_CAP = 100000;

interface DeviceRow {
  id: string;
  name: string | null;
  platform: string | null;
}

interface EventRow {
  id: string;
  kind: string;
  captured_at: string;
  received_at: string;
  payload: string;
  encrypted: number;
  source: string | null;
}

interface DecodedMessage {
  id: string;
  capturedAt: string;
  app: string;
  name: string;
  text: string;
  direction: string;
  sender: string;
  source: string | null;
}

function esc(s: unknown): string {
  return String(s ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

/** The conversation name for a message payload, same rule as the dashboard. */
function messageName(p: Record<string, unknown>): string {
  const c = p.conversation;
  if (typeof c === "string" && c) return c;
  const s = p.sender;
  if (typeof s === "string" && s) return s;
  return "Unknown";
}

function decodeMessageRow(r: EventRow): DecodedMessage | null {
  try {
    const p = (r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload)) as Record<
      string,
      unknown
    >;
    const app = typeof p.app === "string" && p.app ? p.app : "Unknown";
    return {
      id: r.id,
      capturedAt: r.captured_at,
      app,
      name: messageName(p),
      text: typeof p.text === "string" ? p.text : "",
      direction: typeof p.direction === "string" ? p.direction : "in",
      sender: typeof p.sender === "string" ? p.sender : "",
      source: r.source,
    };
  } catch {
    return null;
  }
}

/** Devices of this account that have backup-window events, most first. */
function backupDevices(accountId: string) {
  return db
    .prepare(
      `SELECT d.id, d.name, d.platform, COUNT(e.id) AS backupTotal
         FROM devices d JOIN events e ON e.device_id = d.id
        WHERE d.account_id = ? AND e.captured_at < ?
        GROUP BY d.id ORDER BY backupTotal DESC`,
    )
    .all(accountId, BACKUP_CUTOFF) as unknown as (DeviceRow & {
    backupTotal: number;
  })[];
}

function pickDevice(
  devices: (DeviceRow & { backupTotal: number })[],
  wanted: string | undefined,
) {
  return (wanted ? devices.find((d) => d.id === wanted) : devices[0]) ?? devices[0];
}

/** All backup-window message rows for a device, newest first, capped. */
function backupMessageRows(deviceId: string): { rows: EventRow[]; truncated: boolean } {
  const rows = db
    .prepare(
      `SELECT id, kind, captured_at, received_at, payload, encrypted, source FROM events
        WHERE device_id = ? AND captured_at < ? AND kind = 'message'
        ORDER BY captured_at DESC, id DESC LIMIT ?`,
    )
    .all(deviceId, BACKUP_CUTOFF, SCAN_CAP) as unknown as EventRow[];
  return { rows, truncated: rows.length === SCAN_CAP };
}

function cldPageHtml(): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Cloudflare backup — /cld</title>
<style>
*{box-sizing:border-box}
body{font-family:system-ui,-apple-system,sans-serif;margin:0;line-height:1.45;color:#111}
header{padding:12px 16px;border-bottom:1px solid #ddd}
header h1{font-size:20px;margin:0}
header p{margin:4px 0 0;color:#555;font-size:14px}
.muted{color:#555;font-size:14px}
.box{border:1px solid #ccc;border-radius:8px;padding:12px;margin:16px}
button,input,select{font-size:15px;padding:6px 8px;margin:2px}
input{width:100%;max-width:320px}
label{display:block;margin:6px 0}
#listSearchRow{display:flex;gap:6px;align-items:center;margin:6px 0}
#listSearchRow input{flex:1;min-width:0}
#threadSearchRow input{flex:1;min-width:0}
#threadSearchRow button{white-space:nowrap}
#app{display:none;height:calc(100vh - 73px)}
#layout{display:flex;height:100%}
#left{width:340px;min-width:260px;border-right:1px solid #ddd;display:flex;flex-direction:column;overflow:hidden}
#leftBar{padding:10px 12px;border-bottom:1px solid #eee}
#convList{overflow-y:auto;flex:1}
.conv-row{display:block;width:100%;text-align:left;background:none;border:none;border-bottom:1px solid #eee;padding:10px 12px;cursor:pointer}
.conv-row:hover{background:#f5f5f5}
.conv-row.active{background:#e8f0fe}
.conv-name{font-weight:600}
.conv-app{color:#555;font-size:13px}
.conv-prev{color:#333;font-size:14px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.conv-meta{color:#777;font-size:12px}
#right{flex:1;display:flex;flex-direction:column;overflow:hidden}
#threadHead{padding:10px 16px;border-bottom:1px solid #eee}
#threadHead h2{margin:0;font-size:17px}
#thread{flex:1;overflow-y:auto;padding:12px 16px}
.bubble{max-width:75%;padding:8px 12px;border-radius:12px;margin:6px 0;white-space:pre-wrap;word-break:break-word}
.bubble.in{background:#f0f0f0;margin-right:auto}
.bubble.out{background:#d9ecff;margin-left:auto}
.bubble .t{color:#666;font-size:12px;margin-top:4px}
.daysep{text-align:center;color:#777;font-size:13px;margin:14px 0 6px}
#earlierBtn{display:block;margin:4px auto 10px}
.empty{padding:24px;color:#555}
@media (max-width:700px){
  #left{width:100%;border-right:none}
  #right{display:none}
  #layout.chat-open #left{display:none}
  #layout.chat-open #right{display:flex}
  #backBtn{display:inline-block !important}
}
#backBtn{display:none;margin-right:8px}
</style>
</head>
<body>
<header>
<h1>Cloudflare backup</h1>
<p>Only the backup data copied from Cloudflare: messages captured before 8 Dec 2026. Live AWS data stays in the main dashboard. The copy is done — 55,273 backup messages. Nothing here writes or deletes anything. Temporary page, deleted when the check is done.</p>
</header>
<div class="box" id="loginBox">
<h2>Sign in</h2>
<p class="muted">Sign in with the same parent account you use for the dashboard.</p>
<label>Email <input id="email" type="email" autocomplete="username"></label>
<label>Password <input id="password" type="password" autocomplete="current-password"></label>
<button id="loginBtn">Sign in</button>
<p id="loginErr" style="color:#b00"></p>
</div>
<div id="app">
<div id="layout">
<div id="left">
<div id="leftBar">
<label>Device <select id="deviceSel"></select></label>
<label>App <select id="appSel"><option value="">All apps</option></select></label>
<div id="listSearchRow"><input id="listSearch" type="search" placeholder="Search names and messages…" aria-label="Search conversations"><button id="listSearchClear" style="display:none">Clear</button></div>
<div class="muted" style="font-size:12px">Searches conversation names and loaded message text.</div>
<div id="summary" class="muted">Loading…</div>
<button id="refreshBtn">Refresh</button>
</div>
<div id="convList"></div>
</div>
<div id="right">
<div id="threadHead"><button id="backBtn">&larr; Back</button><h2 id="threadTitle">Pick a conversation</h2><div id="threadMeta" class="muted"></div><div id="threadSearchRow" style="display:none;margin-top:8px"><input id="threadSearch" type="search" placeholder="Search in this conversation…" aria-label="Search in this conversation"><button id="threadSearchClear" style="display:none">Clear</button><span id="threadSearchCount" class="muted"></span></div></div>
<div id="thread"><div class="empty">Pick a conversation on the left to read all its backup messages.</div></div>
</div>
</div>
</div>
<script>
let token = "";
let deviceId = "";
let appFilter = "";
let convs = [];
let activeKey = "";
let listQuery = "";
let threadQuery = "";
let threadMessages = [];
// Messages of conversations already opened in this session, by conversation
// key. The list only loads each conversation's last message, so the general
// search also checks these loaded threads.
let threadCache = {};
let threadBefore = "", threadBeforeId = "";
let threadApp = "", threadName = "";
const $ = (id) => document.getElementById(id);
function esc(s){return String(s ?? "").replaceAll("&","&amp;").replaceAll("<","&lt;").replaceAll(">","&gt;").replaceAll('"',"&quot;").replaceAll("'","&#39;");}
function fmtTime(at){ const d = new Date(at); return d.toLocaleString([], {month:"short", day:"numeric", hour:"2-digit", minute:"2-digit"}); }
function dayOf(at){ return new Date(at).toDateString(); }
async function api(path){
  const r = await fetch(path, {headers:{authorization:"Bearer "+token}});
  if(!r.ok) throw new Error("request failed: "+r.status);
  return r.json();
}
// General search, like the dashboard's conversation-list search: a
// conversation matches when its name matches, or when any loaded message
// text matches — its last message, or a message in a thread already opened
// this session. Words that appear only in older messages of a conversation
// that was never opened cannot match; the page never loads those texts.
function listMatches(c){
  const q = listQuery.trim().toLowerCase();
  if(!q) return true;
  if(c.name.toLowerCase().includes(q)) return true;
  if((c.lastText||"").toLowerCase().includes(q)) return true;
  const cached = threadCache[c.key] || [];
  return cached.some(m => (m.text||"").toLowerCase().includes(q));
}
// The message to preview for a conversation: while searching, the most
// recent message whose text matches the query, so the parent sees why it
// matched; otherwise the last message, as before. When the name matches,
// the last message is still the preview.
function matchPreview(c){
  const q = listQuery.trim().toLowerCase();
  if(!q || c.name.toLowerCase().includes(q)) return c.lastText || "";
  const cached = threadCache[c.key] || [];
  const hits = cached.filter(m => (m.text||"").toLowerCase().includes(q));
  if(hits.length) return hits[hits.length-1].text;
  return c.lastText || "";
}
function renderList(){
  const q = listQuery.trim();
  // The App filter keeps working while searching: the search runs within the
  // filtered app.
  const list = convs.filter(c => (!appFilter || c.app === appFilter) && listMatches(c));
  const el = $("convList");
  el.innerHTML = "";
  if(list.length === 0){
    el.innerHTML = q ? '<div class="empty">No conversations match "'+esc(q)+'".</div>' : '<div class="empty">No backup conversations yet.</div>';
    return;
  }
  for(const c of list){
    const b = document.createElement("button");
    b.className = "conv-row" + (c.key === activeKey ? " active" : "");
    b.innerHTML = '<div class="conv-name">'+esc(c.name)+'</div><div class="conv-app">'+esc(c.app)+' · '+Number(c.count).toLocaleString()+' messages</div><div class="conv-prev">'+esc(matchPreview(c))+'</div><div class="conv-meta">'+esc(fmtTime(c.lastAt))+'</div>';
    b.addEventListener("click", ()=> openConversation(c));
    el.appendChild(b);
  }
}
// In-conversation search, like the dashboard's in-chat search: filters the
// open thread's loaded messages to just the ones containing the word.
function threadFiltered(){
  const q = threadQuery.trim().toLowerCase();
  if(!q) return threadMessages;
  return threadMessages.filter(m => (m.text||"").toLowerCase().includes(q));
}
function renderThreadView(){
  const thread = $("thread");
  thread.innerHTML = "";
  if(threadBefore){
    const b = document.createElement("button");
    b.id = "earlierBtn"; b.textContent = "Load earlier messages";
    b.addEventListener("click", loadEarlier);
    thread.appendChild(b);
  }
  const msgs = threadFiltered();
  const q = threadQuery.trim();
  const countEl = $("threadSearchCount");
  if(q){
    // Earlier messages are not loaded yet, so they cannot match: say so.
    countEl.textContent = msgs.length + (msgs.length === 1 ? " match" : " matches") + ' for "' + q + '"' + (threadBefore ? " · loaded messages only" : "");
  } else {
    countEl.textContent = "";
  }
  $("threadSearchClear").style.display = q ? "" : "none";
  if(msgs.length === 0){
    const div = document.createElement("div");
    div.className = "empty";
    div.textContent = q ? 'No messages match "' + q + '" in this conversation.' : "No messages in this conversation.";
    thread.appendChild(div);
    return;
  }
  let lastDay = "";
  const frag = document.createDocumentFragment();
  for(const m of msgs){
    const d = dayOf(m.capturedAt);
    if(d !== lastDay){ lastDay = d; const sep = document.createElement("div"); sep.className = "daysep"; sep.textContent = new Date(m.capturedAt).toLocaleDateString([], {weekday:"short", month:"short", day:"numeric", year:"numeric"}); frag.appendChild(sep); }
    const div = document.createElement("div");
    div.className = "bubble " + (m.direction === "out" ? "out" : "in");
    div.innerHTML = '<div>'+esc(m.text)+'</div><div class="t">'+esc(fmtTime(m.capturedAt))+(m.sender ? ' · '+esc(m.sender) : '')+'</div>';
    frag.appendChild(div);
  }
  thread.appendChild(frag);
}
// Show an error where the user can see it. After sign-in the login box is
// hidden, so writing only to #loginErr would leave a stuck blank app.
function showError(msg){
  $("loginErr").textContent = msg;
  if($("loginBox").style.display === "none"){
    $("summary").textContent = msg;
  }
}
function applyConversations(d){
  convs = d.conversations;
  // The summary shows the count for the selected app, not the total across
  // all apps: when TikTok is selected it shows the TikTok backup count.
  const total = Number(d.totalMessages).toLocaleString();
  const appPart = appFilter ? " in " + appFilter : "";
  $("summary").textContent = d.device.name + " — " + total + " backup messages" + appPart + (d.truncated ? " (showing the most recent " + Number(d.scanned).toLocaleString() + ")" : "") + ". Copy is done.";
  // The server returns every app in the backup, even when the list is
  // filtered to one app, so the dropdown keeps all its options.
  const apps = (d.apps && d.apps.length ? d.apps : [...new Set(convs.map(c => c.app))]).sort();
  $("appSel").innerHTML = '<option value="">All apps</option>' + apps.map(a=>'<option value="'+esc(a)+'"'+(a===appFilter?" selected":"")+'>'+esc(a)+'</option>').join("");
  renderList();
  return d;
}
async function loadConversations(){
  let url = "/cld/conversations?device="+encodeURIComponent(deviceId)+"&limit=2000";
  if(appFilter) url += "&app="+encodeURIComponent(appFilter);
  const d = await api(url);
  return applyConversations(d);
}
async function openConversation(c){
  activeKey = c.key; threadApp = c.app; threadName = c.name;
  threadBefore = ""; threadBeforeId = "";
  $("threadTitle").textContent = c.name;
  $("threadMeta").textContent = c.app + " · " + Number(c.count).toLocaleString() + " messages · backup only";
  $("layout").classList.add("chat-open");
  // A new conversation starts with a clean in-chat search, like the
  // dashboard — do not carry a word typed in one conversation into the next.
  threadQuery = ""; $("threadSearch").value = "";
  $("threadSearchRow").style.display = "flex";
  renderList();
  try{
    const d = await api("/cld/conversation?device="+encodeURIComponent(deviceId)+"&app="+encodeURIComponent(c.app)+"&name="+encodeURIComponent(c.name)+"&limit=500");
    threadBefore = d.nextBefore || ""; threadBeforeId = d.nextBeforeId || "";
    threadMessages = d.messages;
    threadCache[c.key] = d.messages;
    renderThreadView();
    $("thread").scrollTop = $("thread").scrollHeight;
  }catch(e){ showError(e.message); }
}
async function loadEarlier(){
  if(!threadBefore) return;
  try{
    const d = await api("/cld/conversation?device="+encodeURIComponent(deviceId)+"&app="+encodeURIComponent(threadApp)+"&name="+encodeURIComponent(threadName)+"&limit=500&before="+encodeURIComponent(threadBefore)+"&beforeId="+encodeURIComponent(threadBeforeId));
    threadBefore = d.nextBefore || ""; threadBeforeId = d.nextBeforeId || "";
    const thread = $("thread");
    const prevH = thread.scrollHeight;
    threadMessages = [...d.messages, ...threadMessages];
    threadCache[activeKey] = threadMessages;
    renderThreadView();
    thread.scrollTop = thread.scrollHeight - prevH;
  }catch(e){ showError(e.message); }
}
$("loginBtn").addEventListener("click", async ()=>{
  $("loginErr").textContent = "";
  const btn = $("loginBtn");
  btn.disabled = true;
  const oldLabel = btn.textContent;
  btn.textContent = "Signing in, please wait…";
  try{
    const r = await fetch("/v1/sessions", {method:"POST", headers:{"content-type":"application/json"}, body: JSON.stringify({email:$("email").value, password:$("password").value})});
    if(!r.ok) throw new Error("sign-in failed, check the email and password");
    const j = await r.json();
    token = j.token;
    const d = await api("/cld/conversations?limit=2000");
    deviceId = d.device.id;
    $("deviceSel").innerHTML = d.devices.map(x=>'<option value="'+esc(x.id)+'"'+(x.id===deviceId?" selected":"")+'>'+esc(x.name||x.id)+' — '+Number(x.backupTotal).toLocaleString()+' backup events</option>').join("");
    $("loginBox").style.display="none";
    // #app is display:none in the stylesheet, so clearing the inline style
    // would leave it hidden and sign-in would land on a blank page.
    // Set it explicitly to block.
    $("app").style.display="block";
    // Reuse the conversations we already fetched instead of scanning again.
    applyConversations(d);
    if(convs.length > 0) await openConversation(convs[0]);
  }catch(e){ showError(e.message); }
  finally{ btn.disabled = false; btn.textContent = oldLabel; }
});
$("deviceSel").addEventListener("change", async ()=>{ deviceId = $("deviceSel").value; activeKey=""; threadMessages = []; threadQuery = ""; threadCache = {}; $("threadSearch").value = ""; $("threadSearchRow").style.display = "none"; $("layout").classList.remove("chat-open"); $("thread").innerHTML = '<div class="empty">Pick a conversation on the left to read all its backup messages.</div>'; $("threadTitle").textContent = "Pick a conversation"; $("threadMeta").textContent = ""; try{ await loadConversations(); }catch(e){ showError(e.message); } });
$("appSel").addEventListener("change", async ()=>{ appFilter = $("appSel").value; activeKey=""; threadMessages = []; threadQuery = ""; threadCache = {}; $("threadSearch").value = ""; $("threadSearchRow").style.display = "none"; $("layout").classList.remove("chat-open"); $("thread").innerHTML = '<div class="empty">Pick a conversation on the left to read all its backup messages.</div>'; $("threadTitle").textContent = "Pick a conversation"; $("threadMeta").textContent = ""; try{ await loadConversations(); }catch(e){ showError(e.message); } });
$("refreshBtn").addEventListener("click", async ()=>{ try{ const open = convs.find(c => c.key === activeKey); await loadConversations(); if(open){ const again = convs.find(c => c.key === activeKey); if(again) await openConversation(again); } }catch(e){ showError(e.message); } });
$("backBtn").addEventListener("click", ()=>{ $("layout").classList.remove("chat-open"); });
$("listSearch").addEventListener("input", ()=>{ listQuery = $("listSearch").value; $("listSearchClear").style.display = listQuery ? "" : "none"; renderList(); });
$("listSearchClear").addEventListener("click", ()=>{ $("listSearch").value = ""; listQuery = ""; $("listSearchClear").style.display = "none"; renderList(); });
$("threadSearch").addEventListener("input", ()=>{ threadQuery = $("threadSearch").value; renderThreadView(); });
$("threadSearchClear").addEventListener("click", ()=>{ $("threadSearch").value = ""; threadQuery = ""; renderThreadView(); });
</script>
</body>
</html>`;
}

export function registerCldRoutes(app: FastifyInstance): void {
  // The page shell. Data needs a login; see the endpoints below.
  app.get("/cld", async (_req, reply) => {
    return reply.header("cache-control", "no-store").type("text/html").send(cldPageHtml());
  });

  // Read-only backup data for one of the signed-in account's devices.
  app.get("/cld/data", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;

    const query = z
      .object({
        device: z.string().optional(),
        kind: z.string().max(80).optional(),
        limit: z.coerce.number().int().min(1).max(200).default(50),
        before: z.string().optional(),
        beforeId: z.string().optional(),
      })
      .safeParse(req.query);
    if (!query.success) return reply.code(400).send({ error: "invalid_query" });
    const { kind, limit, before, beforeId } = query.data;

    // Devices of this account that have backup-window events, most first.
    // The default is the one with the most backup events (G).
    const devices = backupDevices(accountId);
    if (devices.length === 0) {
      return reply.send({
        device: null,
        devices: [],
        total: 0,
        byKind: [],
        byDay: [],
        events: [],
        nextBefore: null,
        nextBeforeId: null,
        backupCutoff: BACKUP_CUTOFF,
        note: "No backup events on this server yet.",
      });
    }
    const device = pickDevice(devices, query.data.device);
    if (!device) return reply.code(404).send({ error: "not_found" });

    const totalRow = db
      .prepare(
        "SELECT COUNT(*) AS n FROM events WHERE device_id = ? AND captured_at < ?",
      )
      .get(device.id, BACKUP_CUTOFF) as { n: number };
    const byKind = db
      .prepare(
        `SELECT kind, COUNT(*) AS count FROM events
          WHERE device_id = ? AND captured_at < ?
          GROUP BY kind ORDER BY count DESC`,
      )
      .all(device.id, BACKUP_CUTOFF) as { kind: string; count: number }[];
    const byDay = db
      .prepare(
        `SELECT substr(captured_at, 1, 10) AS day, COUNT(*) AS count FROM events
          WHERE device_id = ? AND captured_at < ?
          GROUP BY day ORDER BY day DESC`,
      )
      .all(device.id, BACKUP_CUTOFF) as { day: string; count: number }[];

    const conds = ["device_id = ?", "captured_at < ?"];
    const args: unknown[] = [device.id, BACKUP_CUTOFF];
    if (kind) {
      conds.push("kind = ?");
      args.push(kind);
    }
    if (before) {
      conds.push("(captured_at < ? OR (captured_at = ? AND id < ?))");
      args.push(before, before, beforeId ?? "");
    }
    args.push(limit);
    const rows = db
      .prepare(
        `SELECT id, kind, captured_at, received_at, payload, encrypted, source FROM events
          WHERE ${conds.join(" AND ")} ORDER BY captured_at DESC, id DESC LIMIT ?`,
      )
      .all(...(args as never[])) as unknown as EventRow[];

    const events = rows.map((r) => {
      try {
        const payload = r.encrypted ? decryptJson(r.payload) : JSON.parse(r.payload);
        return {
          id: r.id,
          kind: r.kind,
          capturedAt: r.captured_at,
          receivedAt: r.received_at,
          source: r.source,
          payload,
        };
      } catch {
        return {
          id: r.id,
          kind: r.kind,
          capturedAt: r.captured_at,
          receivedAt: r.received_at,
          source: r.source,
          undecryptable: true,
          payload: null,
        };
      }
    });
    const last = rows.length === limit ? rows[rows.length - 1] : null;
    return reply
      .header("cache-control", "no-store")
      .send({
        device: { id: device.id, name: device.name, platform: device.platform },
        devices: devices.map((d) => ({
          id: d.id,
          name: d.name,
          platform: d.platform,
          backupTotal: d.backupTotal,
        })),
        total: totalRow.n,
        byKind,
        byDay,
        events,
        nextBefore: last ? last.captured_at : null,
        nextBeforeId: last ? last.id : null,
        backupCutoff: BACKUP_CUTOFF,
        note: "Backup window: captured before 8 Dec 2026. Copy is done.",
      });
  });

  // Conversation list for the backup window, like the dashboard's chat list:
  // one row per app + conversation name, most recently active first, with the
  // last message as the preview. Only backup-window messages count.
  app.get("/cld/conversations", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;

    const query = z
      .object({
        device: z.string().optional(),
        app: z.string().max(200).optional(),
        limit: z.coerce.number().int().min(1).max(5000).default(2000),
      })
      .safeParse(req.query);
    if (!query.success) return reply.code(400).send({ error: "invalid_query" });

    const devices = backupDevices(accountId);
    if (devices.length === 0) {
      return reply.header("cache-control", "no-store").send({
        device: null,
        devices: [],
        totalMessages: 0,
        totalMessagesAll: 0,
        apps: [],
        conversations: [],
        scanned: 0,
        truncated: false,
        backupCutoff: BACKUP_CUTOFF,
      });
    }
    const device = pickDevice(devices, query.data.device);
    if (!device) return reply.code(404).send({ error: "not_found" });

    // Load everything: the App filter is applied server-side, before the
    // slice, so TikTok returns all 81 TikTok conversations instead of only
    // the one that happens to be in the top 50 across all apps. The limit
    // is 2000 by default, far above the 738 conversations in the backup.
    const appFilter = query.data.app;
    const { rows, truncated } = backupMessageRows(device.id);
    const groups = new Map<
      string,
      { key: string; app: string; name: string; count: number; lastAt: string; lastText: string; lastDirection: string; firstAt: string }
    >();
    const appsSet = new Set<string>();
    let totalMessages = 0;
    let totalMessagesAll = 0;
    for (const r of rows) {
      const m = decodeMessageRow(r);
      if (!m) continue;
      totalMessagesAll += 1;
      appsSet.add(m.app);
      if (appFilter && m.app !== appFilter) continue;
      totalMessages += 1;
      const key = `${m.app}|${m.name}`;
      const g = groups.get(key);
      if (g) {
        g.count += 1;
        g.firstAt = m.capturedAt;
      } else {
        groups.set(key, {
          key,
          app: m.app,
          name: m.name,
          count: 1,
          lastAt: m.capturedAt,
          lastText: m.text,
          lastDirection: m.direction,
          firstAt: m.capturedAt,
        });
      }
    }
    const conversations = [...groups.values()]
      .sort((a, b) => b.lastAt.localeCompare(a.lastAt))
      .slice(0, query.data.limit);
    return reply.header("cache-control", "no-store").send({
      device: { id: device.id, name: device.name, platform: device.platform },
      devices: devices.map((d) => ({
        id: d.id,
        name: d.name,
        platform: d.platform,
        backupTotal: d.backupTotal,
      })),
      totalMessages,
      totalMessagesAll,
      apps: [...appsSet].sort(),
      conversations,
      scanned: rows.length,
      truncated,
      backupCutoff: BACKUP_CUTOFF,
    });
  });

  // One conversation's whole backup thread, oldest message first. `before`
  // loads earlier messages: the first call returns the newest `limit`
  // messages, and each later call returns the next older batch.
  app.get("/cld/conversation", async (req, reply) => {
    const accountId = await requireAccount(req, reply);
    if (!accountId) return;

    const query = z
      .object({
        device: z.string().optional(),
        app: z.string().min(1).max(200),
        name: z.string().min(1).max(500),
        limit: z.coerce.number().int().min(1).max(1000).default(500),
        before: z.string().optional(),
        beforeId: z.string().optional(),
      })
      .safeParse(req.query);
    if (!query.success) return reply.code(400).send({ error: "invalid_query" });
    const { app: appName, name, limit, before, beforeId } = query.data;

    const devices = backupDevices(accountId);
    if (devices.length === 0) {
      return reply.header("cache-control", "no-store").send({
        device: null,
        app: appName,
        name,
        total: 0,
        messages: [],
        nextBefore: null,
        nextBeforeId: null,
        truncated: false,
      });
    }
    const device = pickDevice(devices, query.data.device);
    if (!device) return reply.code(404).send({ error: "not_found" });

    const { rows, truncated } = backupMessageRows(device.id);
    const matching: DecodedMessage[] = [];
    for (const r of rows) {
      const m = decodeMessageRow(r);
      if (!m) continue;
      if (m.app === appName && m.name === name) matching.push(m);
    }
    // matching is newest first (rows were DESC). Apply the before cursor, then
    // take the newest `limit` of what is left; display oldest first.
    let afterCursor = matching;
    if (before) {
      afterCursor = matching.filter(
        (m) =>
          m.capturedAt < before ||
          (m.capturedAt === before && m.id < (beforeId ?? "")),
      );
    }
    const pageNewestFirst = afterCursor.slice(0, limit);
    const hasMore = afterCursor.length > limit;
    const messages = [...pageNewestFirst].reverse();
    const oldest = pageNewestFirst[pageNewestFirst.length - 1];
    return reply.header("cache-control", "no-store").send({
      device: { id: device.id, name: device.name, platform: device.platform },
      app: appName,
      name,
      total: matching.length,
      messages: messages.map((m) => ({
        id: m.id,
        capturedAt: m.capturedAt,
        text: m.text,
        direction: m.direction,
        sender: m.sender,
        source: m.source,
        app: m.app,
      })),
      nextBefore: hasMore && oldest ? oldest.capturedAt : null,
      nextBeforeId: hasMore && oldest ? oldest.id : null,
      truncated,
    });
  });
}
