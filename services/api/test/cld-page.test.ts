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
