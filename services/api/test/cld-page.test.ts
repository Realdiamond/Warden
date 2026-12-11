import { test } from "node:test";
import assert from "node:assert/strict";
import vm from "node:vm";

// Fixed secrets + in-memory DB, set before importing anything that reads config.
process.env.ANDSV_DB = ":memory:";
process.env.ANDSV_JWT_SECRET = "test-jwt-secret-for-cld-tests-only";
process.env.ANDSV_ENCRYPTION_KEY =
  "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

const { buildServer } = await import("../src/server.ts");

const app = await buildServer();

/** Minimal DOM stub: just enough for the /cld page script to run. */
function makeEl(id: string) {
  const listeners: Record<string, ((...args: unknown[]) => unknown)[]> = {};
  const el: Record<string, unknown> & {
    style: Record<string, string>;
    children: unknown[];
    classList: { add: () => void; remove: () => void };
  } = {
    id,
    style: {},
    children: [],
    textContent: "",
    value: "",
    disabled: false,
    scrollTop: 0,
    scrollHeight: 0,
    className: "",
    classList: { add: () => {}, remove: () => {} },
    addEventListener(type: string, fn: (...args: unknown[]) => unknown) {
      (listeners[type] ??= []).push(fn);
    },
    appendChild(child: unknown) {
      el.children.push(child);
      return child;
    },
    prepend(child: unknown) {
      el.children.unshift(child);
      return child;
    },
    remove() {},
  } as never;
  // Like a real browser, assigning innerHTML="" drops the child nodes; the
  // page relies on that to re-render the conversation list.
  let _innerHTML = "";
  Object.defineProperty(el, "innerHTML", {
    get: () => _innerHTML,
    set: (v: unknown) => {
      _innerHTML = String(v);
      if (String(v) === "") el.children.length = 0;
    },
  });
  (el as Record<string, unknown>)._listeners = listeners;
  return el;
}

test("/cld general search filters the list and in-chat search filters the thread", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  const script = page.body.match(/<script>([\s\S]*)<\/script>/)?.[1];
  assert.ok(script, "page contains its inline script");

  const elements: Record<string, ReturnType<typeof makeEl>> = {};
  const documentStub = {
    getElementById: (id: string) => (elements[id] ??= makeEl(id)),
    createElement: (tag: string) => makeEl(tag),
    createDocumentFragment: () => {
      const frag = {
        children: [] as unknown[],
        appendChild(child: unknown) {
          frag.children.push(child);
          return child;
        },
      };
      return frag;
    },
  };
  const htmlOf = (el: unknown) => (el as { innerHTML: string }).innerHTML;
  const textOf = (el: unknown) => (el as { textContent: string }).textContent;
  // The stub's appendChild pushes a DocumentFragment as one child, where a
  // real DOM would splice the fragment's children in: count through a
  // fragment, but count directly-appended nodes (empty message, earlier
  // button) as themselves — every stub element has a children array, so
  // only a non-empty one means "fragment".
  const threadKids = () =>
    (elements["thread"].children as unknown[]).flatMap((c) => {
      const kids = (c as { children?: unknown[] }).children;
      return kids && kids.length > 0 ? kids : [c];
    });
  const fire = async (el: unknown, type: string) => {
    const handlers =
      (el as unknown as { _listeners: Record<string, ((...a: unknown[]) => unknown)[]> })
        ._listeners[type] ?? [];
    for (const fn of handlers) await fn();
  };
  const click = async (el: unknown) => fire(el, "click");

  const conversationsPayload = {
    device: { id: "dev-1", name: "G phone", platform: "android" },
    devices: [{ id: "dev-1", name: "G phone", platform: "android", backupTotal: 3 }],
    totalMessages: 3,
    conversations: [
      {
        key: "com.whatsapp|Mum",
        app: "com.whatsapp",
        name: "Mum",
        count: 2,
        lastAt: "2026-12-02T13:43:56.394Z",
        lastText: "see you soon",
        lastDirection: "in",
        firstAt: "2026-12-02T10:00:00.000Z",
      },
      {
        key: "com.whatsapp|Dad",
        app: "com.whatsapp",
        name: "Dad",
        count: 1,
        lastAt: "2026-12-02T09:00:00.000Z",
        lastText: "hello dad",
        lastDirection: "in",
        firstAt: "2026-12-02T09:00:00.000Z",
      },
    ],
    scanned: 3,
    truncated: false,
    backupCutoff: "2026-12-08T00:00:00.000Z",
  };
  const threadFor = (name: string, messages: unknown[]) => ({
    device: { id: "dev-1", name: "G phone", platform: "android" },
    app: "com.whatsapp",
    name,
    total: messages.length,
    messages,
    nextBefore: null,
    nextBeforeId: null,
    truncated: false,
  });
  const threads: Record<string, unknown> = {
    Mum: threadFor("Mum", [
      { id: "m1", capturedAt: "2026-12-02T10:00:00.000Z", text: "hi mum", direction: "in", sender: "Mum", source: "chat", app: "com.whatsapp" },
      { id: "m2", capturedAt: "2026-12-02T13:43:56.394Z", text: "see you soon", direction: "in", sender: "Mum", source: "chat", app: "com.whatsapp" },
    ]),
    Dad: threadFor("Dad", [
      { id: "d1", capturedAt: "2026-12-02T09:00:00.000Z", text: "hello dad", direction: "in", sender: "Dad", source: "chat", app: "com.whatsapp" },
    ]),
  };

  const fetchStub = async (url: string) => {
    if (url.startsWith("/v1/sessions")) {
      return { ok: true, status: 200, json: async () => ({ token: "test-token" }) };
    }
    if (url.startsWith("/cld/conversations")) {
      return { ok: true, status: 200, json: async () => conversationsPayload };
    }
    if (url.startsWith("/cld/conversation")) {
      const name = new URL(url, "http://x").searchParams.get("name") ?? "Mum";
      return { ok: true, status: 200, json: async () => threads[name] ?? threads["Mum"] };
    }
    return { ok: false, status: 404, json: async () => ({}) };
  };

  const sandbox: Record<string, unknown> = { document: documentStub, fetch: fetchStub, console };
  vm.createContext(sandbox);
  vm.runInContext(script, sandbox);

  // Both search boxes exist on the page.
  assert.ok(elements["listSearch"], "general search box exists");
  assert.ok(elements["threadSearch"], "in-conversation search box exists");

  (documentStub.getElementById("email") as Record<string, unknown>).value =
    "parent@example.com";
  (documentStub.getElementById("password") as Record<string, unknown>).value =
    "supersecret";
  await click(elements["loginBtn"]);
  // Mum is newest, so her thread opens first.
  assert.equal(elements["convList"].children.length, 2);
  assert.equal(elements["threadTitle"].textContent, "Mum");
  assert.equal(elements["threadSearchRow"].style.display, "flex");

  // General search by conversation name.
  (elements["listSearch"] as Record<string, unknown>).value = "dad";
  await fire(elements["listSearch"], "input");
  assert.equal(elements["convList"].children.length, 1);
  assert.match(htmlOf(elements["convList"].children[0]), /Dad/);

  // General search by the last message's text.
  (elements["listSearch"] as Record<string, unknown>).value = "see you";
  await fire(elements["listSearch"], "input");
  assert.equal(elements["convList"].children.length, 1);
  assert.match(htmlOf(elements["convList"].children[0]), /Mum/);

  // General search by an older message in a thread already opened.
  (elements["listSearch"] as Record<string, unknown>).value = "hi mum";
  await fire(elements["listSearch"], "input");
  assert.equal(elements["convList"].children.length, 1);
  assert.match(htmlOf(elements["convList"].children[0]), /Mum/);

  // No match: the list is empty and says so.
  (elements["listSearch"] as Record<string, unknown>).value = "zzz";
  await fire(elements["listSearch"], "input");
  assert.equal(elements["convList"].children.length, 0);
  assert.match(htmlOf(elements["convList"]), /No conversations match/);

  // Clear restores the full list.
  await click(elements["listSearchClear"]);
  assert.equal(elements["convList"].children.length, 2);
  assert.equal((elements["listSearch"] as Record<string, unknown>).value, "");

  // In-conversation search: Mum's thread has "hi mum" and "see you soon".
  (elements["threadSearch"] as Record<string, unknown>).value = "see";
  await fire(elements["threadSearch"], "input");
  assert.match(textOf(elements["threadSearchCount"]), /1 match/);
  // One day separator plus the one matching bubble.
  assert.equal(threadKids().length, 2);

  (elements["threadSearch"] as Record<string, unknown>).value = "zzz";
  await fire(elements["threadSearch"], "input");
  assert.match(textOf(elements["threadSearchCount"]), /0 matches/);
  assert.equal(threadKids().length, 1, "only the empty message");
  assert.match(textOf(threadKids()[0]), /No messages match/);

  // Clear restores the full thread: one day separator plus two bubbles.
  await click(elements["threadSearchClear"]);
  assert.equal(threadKids().length, 3);
  assert.equal(textOf(elements["threadSearchCount"]), "");

  // Opening another conversation resets the in-chat search.
  (elements["listSearch"] as Record<string, unknown>).value = "";
  await fire(elements["listSearch"], "input");
  const dadRow = elements["convList"].children.find((b) => htmlOf(b).includes("Dad"));
  assert.ok(dadRow, "Dad row present");
  await click(dadRow);
  assert.equal(elements["threadTitle"].textContent, "Dad");
  assert.equal((elements["threadSearch"] as Record<string, unknown>).value, "");
  assert.equal(textOf(elements["threadSearchCount"]), "");
});

test("/cld sign-in shows the conversation app instead of a blank page", async () => {
  const page = await app.inject({ method: "GET", url: "/cld" });
  assert.equal(page.statusCode, 200);
  const script = page.body.match(/<script>([\s\S]*)<\/script>/)?.[1];
  assert.ok(script, "page contains its inline script");

  const elements: Record<string, ReturnType<typeof makeEl>> = {};
  const documentStub = {
    getElementById: (id: string) => (elements[id] ??= makeEl(id)),
    createElement: (tag: string) => makeEl(tag),
    createDocumentFragment: () => {
      const frag = {
        children: [] as unknown[],
        appendChild(child: unknown) {
          frag.children.push(child);
          return child;
        },
      };
      return frag;
    },
  };

  const conversationsPayload = {
    device: { id: "dev-1", name: "G phone", platform: "android" },
    devices: [{ id: "dev-1", name: "G phone", platform: "android", backupTotal: 2 }],
    totalMessages: 2,
    conversations: [
      {
        key: "com.whatsapp|Mum",
        app: "com.whatsapp",
        name: "Mum",
        count: 2,
        lastAt: "2026-12-02T13:43:56.394Z",
        lastText: "see you soon",
        lastDirection: "in",
        firstAt: "2026-12-02T10:00:00.000Z",
      },
    ],
    scanned: 2,
    truncated: false,
    backupCutoff: "2026-12-08T00:00:00.000Z",
  };
  const threadPayload = {
    device: { id: "dev-1", name: "G phone", platform: "android" },
    app: "com.whatsapp",
    name: "Mum",
    total: 2,
    messages: [
      {
        id: "m1",
        capturedAt: "2026-12-02T10:00:00.000Z",
        text: "hi mum",
        direction: "in",
        sender: "Mum",
        source: "chat",
        app: "com.whatsapp",
      },
      {
        id: "m2",
        capturedAt: "2026-12-02T13:43:56.394Z",
        text: "see you soon",
        direction: "in",
        sender: "Mum",
        source: "chat",
        app: "com.whatsapp",
      },
    ],
    nextBefore: null,
    nextBeforeId: null,
    truncated: false,
  };

  const calls: string[] = [];
  const fetchStub = async (url: string) => {
    calls.push(url);
    if (url.startsWith("/v1/sessions")) {
      return { ok: true, status: 200, json: async () => ({ token: "test-token" }) };
    }
    if (url.startsWith("/cld/conversations")) {
      return { ok: true, status: 200, json: async () => conversationsPayload };
    }
    if (url.startsWith("/cld/conversation")) {
      return { ok: true, status: 200, json: async () => threadPayload };
    }
    return { ok: false, status: 404, json: async () => ({}) };
  };

  const sandbox: Record<string, unknown> = { document: documentStub, fetch: fetchStub, console };
  vm.createContext(sandbox);
  vm.runInContext(script, sandbox);

  (documentStub.getElementById("email") as Record<string, unknown>).value =
    "parent@example.com";
  (documentStub.getElementById("password") as Record<string, unknown>).value =
    "supersecret";
  const loginBtn = elements["loginBtn"];
  const clickHandlers = (
    loginBtn as unknown as { _listeners: Record<string, ((...a: unknown[]) => unknown)[]> }
  )._listeners["click"];
  assert.equal(clickHandlers.length, 1);
  await clickHandlers[0]();

  // After a successful sign-in the login box hides and the app must be
  // visibly shown. #app is display:none in the stylesheet, so the handler
  // must set an explicit display value: clearing it ("") leaves the
  // stylesheet rule in force and the user lands on a blank page with only
  // the header visible. That was the live bug on 2026-12-11.
  assert.equal(elements["loginBox"].style.display, "none");
  assert.equal(elements["app"].style.display, "block");
  assert.match(elements["summary"].textContent as string, /backup messages/);
  assert.equal(elements["convList"].children.length, 1, "conversation list rendered");
  assert.equal(elements["threadTitle"].textContent, "Mum", "first thread opened");
  assert.ok(calls.some((c) => c.startsWith("/cld/conversations")));
  assert.ok(calls.some((c) => c.startsWith("/cld/conversation")));
});
