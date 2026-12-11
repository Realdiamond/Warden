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
// Data is read-only and requires the parent's account login: the page shell is
// public like the dashboard shell, but /cld/data needs a Bearer token from
// POST /v1/sessions. Decryption reuses the server's decryptJson, which tries
// the AWS key first and falls back to the Cloudflare key for copied payloads.
const BACKUP_CUTOFF = "2026-12-08T00:00:00.000Z";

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

function esc(s: unknown): string {
  return String(s ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function cldPageHtml(): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Cloudflare backup — /cld</title>
<style>
body{font-family:system-ui,-apple-system,sans-serif;max-width:900px;margin:0 auto;padding:16px;line-height:1.45;color:#111}
h1{font-size:22px;margin:8px 0}h2{font-size:17px;margin:20px 0 8px}
p{margin:6px 0}.muted{color:#555}.box{border:1px solid #ccc;border-radius:8px;padding:12px;margin:12px 0}
table{border-collapse:collapse;margin:8px 0}td,th{border:1px solid #ddd;padding:4px 10px;text-align:left}
.msg{border-bottom:1px solid #eee;padding:8px 0}.msg .meta{color:#555;font-size:13px}
.msg .text{white-space:pre-wrap;word-break:break-word}
button,input,select{font-size:15px;padding:6px 8px;margin:2px}
input{width:100%;max-width:320px;box-sizing:border-box}
label{display:block;margin:6px 0}
</style>
</head>
<body>
<h1>Cloudflare backup</h1>
<p class="muted">This page shows only the backup data copied from Cloudflare: events captured before 8 Dec 2026. Live AWS data (captured 8 Dec and later) stays in the main dashboard. The copy is still running, so the numbers below will grow as more backup events arrive. Nothing here writes or deletes anything.</p>
<div class="box" id="loginBox">
<h2>Sign in</h2>
<p class="muted">Sign in with the same parent account you use for the dashboard.</p>
<label>Email <input id="email" type="email" autocomplete="username"></label>
<label>Password <input id="password" type="password" autocomplete="current-password"></label>
<button id="loginBtn">Sign in</button>
<p id="loginErr" style="color:#b00"></p>
</div>
<div id="app" style="display:none">
<div class="box">
<label>Device <select id="deviceSel"></select></label>
<label>Kind <select id="kindSel"><option value="message">message</option><option value="">all kinds</option><option value="call">call</option><option value="location">location</option><option value="media">media</option><option value="status">status</option><option value="usage">usage</option></select></label>
<div id="summary" class="muted">Loading…</div>
<h2>By kind</h2><div id="byKind"></div>
<h2>By day</h2><div id="byDay"></div>
</div>
<h2>Messages, newest first</h2>
<div id="list"></div>
<button id="olderBtn">Load older</button>
<p id="listNote" class="muted"></p>
</div>
<script>
let token = "";
let deviceId = "";
let kind = "message";
let before = "", beforeId = "";
const $ = (id) => document.getElementById(id);
function esc(s){return String(s ?? "").replaceAll("&","&amp;").replaceAll("<","&lt;").replaceAll(">","&gt;").replaceAll('"',"&quot;").replaceAll("'","&#39;");}
async function api(path, opts){
  const r = await fetch(path, Object.assign({headers:{authorization:"Bearer "+token}}, opts||{}));
  if(!r.ok) throw new Error("request failed: "+r.status);
  return r.json();
}
async function load(reset){
  if(reset){ before=""; beforeId=""; $("list").innerHTML=""; }
  const q = new URLSearchParams({device:deviceId, kind, limit:"50"});
  if(before){ q.set("before", before); q.set("beforeId", beforeId); }
  const d = await api("/cld/data?"+q.toString());
  $("summary").textContent = d.device.name + " — " + d.total.toLocaleString() + " backup events (captured before 8 Dec 2026). Copy still in progress, so this total grows.";
  $("byKind").innerHTML = "<table><tr><th>Kind</th><th>Count</th></tr>" + d.byKind.map(r=>"<tr><td>"+esc(r.kind)+"</td><td>"+Number(r.count).toLocaleString()+"</td></tr>").join("") + "</table>";
  $("byDay").innerHTML = "<table><tr><th>Day</th><th>Count</th></tr>" + d.byDay.map(r=>"<tr><td>"+esc(r.day)+"</td><td>"+Number(r.count).toLocaleString()+"</td></tr>").join("") + "</table>";
  for(const ev of d.events){
    const div = document.createElement("div");
    div.className = "msg";
    if(ev.undecryptable){
      div.innerHTML = '<div class="meta">'+esc(ev.capturedAt)+' · '+esc(ev.kind)+' · '+esc(ev.source||"")+'</div><div class="text">[could not open this event]</div>';
    } else if(ev.kind === "message"){
      const p = ev.payload || {};
      const who = p.conversation || p.sender || p.app || "";
      const dir = p.direction ? " · " + p.direction : "";
      div.innerHTML = '<div class="meta">'+esc(ev.capturedAt)+' · '+esc(p.app||"")+' · '+esc(who)+esc(dir)+'</div><div class="text">'+esc(p.text ?? "")+'</div>';
    } else {
      div.innerHTML = '<div class="meta">'+esc(ev.capturedAt)+' · '+esc(ev.kind)+' · '+esc(ev.source||"")+'</div><div class="text">'+esc(JSON.stringify(ev.payload))+'</div>';
    }
    $("list").appendChild(div);
  }
  if(d.nextBefore){ before = d.nextBefore; beforeId = d.nextBeforeId; $("olderBtn").style.display=""; }
  else { $("olderBtn").style.display="none"; }
  $("listNote").textContent = d.events.length === 0 && !before ? "No events in this view yet." : "";
}
$("loginBtn").addEventListener("click", async ()=>{
  $("loginErr").textContent = "";
  try{
    const r = await fetch("/v1/sessions", {method:"POST", headers:{"content-type":"application/json"}, body: JSON.stringify({email:$("email").value, password:$("password").value})});
    if(!r.ok) throw new Error("sign-in failed, check the email and password");
    const j = await r.json();
    token = j.token;
    const d = await api("/cld/data?kind=message&limit=50");
    deviceId = d.device.id;
    $("deviceSel").innerHTML = d.devices.map(x=>'<option value="'+esc(x.id)+'"'+(x.id===deviceId?" selected":"")+'>'+esc(x.name||x.id)+' — '+Number(x.backupTotal).toLocaleString()+' backup events</option>').join("");
    $("loginBox").style.display="none";
    $("app").style.display="";
    await load(true);
  }catch(e){ $("loginErr").textContent = e.message; }
});
$("deviceSel").addEventListener("change", async ()=>{ deviceId = $("deviceSel").value; await load(true); });
$("kindSel").addEventListener("change", async ()=>{ kind = $("kindSel").value; await load(true); });
$("olderBtn").addEventListener("click", async ()=>{ await load(false); });
</script>
</body>
</html>`;
}

export function registerCldRoutes(app: FastifyInstance): void {
  // The page shell. Data needs a login; see /cld/data below.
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
    const devices = db
      .prepare(
        `SELECT d.id, d.name, d.platform, COUNT(e.id) AS backupTotal
           FROM devices d JOIN events e ON e.device_id = d.id
          WHERE d.account_id = ? AND e.captured_at < ?
          GROUP BY d.id ORDER BY backupTotal DESC`,
      )
      .all(accountId, BACKUP_CUTOFF) as unknown as (DeviceRow & {
      backupTotal: number;
    })[];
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
        note: "No backup events on this server yet. The copy is still running.",
      });
    }
    const device =
      (query.data.device
        ? devices.find((d) => d.id === query.data.device)
        : devices[0]) ?? devices[0];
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
        note: "Backup window: captured before 8 Dec 2026. Copy still in progress.",
      });
  });
}
