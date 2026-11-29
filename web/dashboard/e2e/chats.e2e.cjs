const { chromium } = require('playwright');
const BASE = 'http://localhost:4100';
const H = (t) => ({ 'content-type': 'application/json', ...(t ? { authorization: 'Bearer ' + t } : {}) });
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

async function seed() {
  const email = `e2e${Date.now()}@example.com`, password = 'supersecret123';
  let r = await fetch(BASE + '/v1/accounts', { method: 'POST', headers: H(), body: JSON.stringify({ email, password }) });
  const acct = (await r.json()).token;
  r = await fetch(BASE + '/v1/devices', { method: 'POST', headers: H(acct), body: JSON.stringify({ name: 'Kid phone' }) });
  const { deviceId, pairCode } = await r.json();
  r = await fetch(BASE + '/v1/pairing', { method: 'POST', headers: H(), body: JSON.stringify({ pairCode, deviceName: 'Kid phone', platform: 'android', appVersion: '0.8.0', consentAcceptedAt: new Date().toISOString() }) });
  const dtok = (await r.json()).deviceToken;
  // Seed 1200 chat messages across 3 conversations + 2 days, to exercise the pagination/full-load.
  const convs = ['Sis Mercy', '🥳🏅👸Mi Amor💍👑💎 that is a very long chat name to test ellipsis truncation', 'Big Sis'];
  const now = Date.now();
  let made = 0;
  for (let c = 0; c < convs.length; c++) {
    let batch = [];
    for (let m = 0; m < 400; m++) {
      const t = new Date(now - (c * 400 + m) * 60000).toISOString(); // spread back in time (covers today+yesterday)
      batch.push({ kind: 'message', capturedAt: t, clientId: `c${c}m${m}`,
        payload: { app: 'com.whatsapp', text: `msg ${m} in ${convs[c].slice(0,6)} — a longer line to test wrapping and truncation nicely`,
          sender: m % 2 ? 'You' : convs[c], source: 'chat', direction: m % 2 ? 'out' : 'in', conversation: convs[c], appTime: `${(m%12)+1}:${String(m%60).padStart(2,'0')} p.m.` } });
      if (batch.length === 200) { await fetch(BASE + '/v1/events/batch', { method: 'POST', headers: H(dtok), body: JSON.stringify({ events: batch }) }); made += batch.length; batch = []; }
    }
    if (batch.length) { await fetch(BASE + '/v1/events/batch', { method: 'POST', headers: H(dtok), body: JSON.stringify({ events: batch }) }); made += batch.length; }
  }
  // a few notifications (alerts)
  await fetch(BASE + '/v1/events/batch', { method: 'POST', headers: H(dtok), body: JSON.stringify({ events: Array.from({length:5},(_,i)=>({ kind:'message', capturedAt:new Date(now-i*120000).toISOString(), clientId:`n${i}`, payload:{ app:'com.whatsapp', text:`alert ${i}`, sender:'Someone', source:'notification' }})) }) });
  return { email, password, deviceId, made };
}

(async () => {
  const fail = (m) => { console.log('FAIL: ' + m); process.exitCode = 1; };
  const { email, password, deviceId, made } = await seed();
  console.log(`seeded ${made} chat messages, device ${deviceId}`);
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const page = await b.newPage({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2 });
  const errs = [];
  page.on('pageerror', e => errs.push('' + e));
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[name=email]', email);
  await page.fill('input[name=password]', password);
  await page.click('button[type=submit]');
  await page.waitForURL('**/devices', { timeout: 10000 }).catch(() => {});
  await page.goto(BASE + `/devices/${deviceId}?tab=chats`, { waitUntil: 'networkidle' });

  // Wait for conversations to load (full-load pages in over a moment).
  let convCount = 0;
  for (let i = 0; i < 40; i++) { convCount = await page.locator('[data-testid=conv-list] .conv-row').count(); if (convCount >= 3) break; await sleep(500); }
  console.log('conversations shown:', convCount);
  if (convCount < 3) fail(`expected 3 conversations, got ${convCount} (chats not loading!)`);

  // Layout: nothing may overflow the 390px viewport.
  const layout = await page.evaluate(() => {
    const de = document.documentElement;
    const panel = document.querySelector('.panel');
    return { pageScrollW: de.scrollWidth, innerW: window.innerWidth, panelW: panel ? panel.offsetWidth : 0 };
  });
  console.log('layout', JSON.stringify(layout));
  if (layout.pageScrollW > layout.innerW + 1) fail(`horizontal overflow: scrollW ${layout.pageScrollW} > ${layout.innerW}`);
  if (layout.panelW > layout.innerW) fail(`panel wider than screen: ${layout.panelW} > ${layout.innerW}`);

  // Open a conversation -> thread with messages; URL gets ?conv=
  await page.locator('[data-testid=conv-list] .conv-row').first().click();
  await page.waitForSelector('[data-testid=chat-thread]', { timeout: 5000 }).catch(() => {});
  const threadMsgs = await page.locator('[data-testid=chat-thread] .msg-text, [data-testid=chat-thread] .bubble, [data-testid=chat-thread] .thread-body *').count();
  const urlHasConv = page.url().includes('conv=');
  console.log('thread opened, urlHasConv:', urlHasConv, 'nodes:', threadMsgs);
  if (!urlHasConv) fail('opening a chat did not put conv in the URL');

  // Back returns to the chat LIST (not home).
  await page.goBack();
  await sleep(600);
  const backToList = await page.locator('[data-testid=conv-list]').count();
  const stillChatsTab = page.url().includes('tab=chats');
  const noConv = !page.url().includes('conv=');
  console.log('after back — list visible:', backToList > 0, 'tab=chats:', stillChatsTab, 'conv cleared:', noConv);
  if (!(backToList > 0 && noConv)) fail('Back did not return to the chat list');

  if (errs.length) fail('page errors: ' + errs.join(' | '));
  await page.screenshot({ path: process.env.SP + '/e2e.png' });
  await b.close();
  console.log(process.exitCode ? '=== E2E FAILED ===' : '=== E2E PASSED ===');
})();
