# Dashboard end-to-end tests

Drive the real built dashboard against a local API (which also serves the
dashboard), seeding realistic data, and assert the whole product works.

- `full.e2e.cjs` — the full suite: login, devices list, all five tabs
  (Today, Chats, Alerts, Calls, Location), the chat flow (list → thread →
  back with URL state), content de-duplication, no horizontal overflow at
  phone width, reload stays on the same tab, and no uncaught page errors.
- `chats.e2e.cjs` — a focused chats-only check.

Run:

    cd web/dashboard && npm run build
    cd ../../services/api
    PORT=4100 ANDSV_DB=:memory: ANDSV_JWT_SECRET=testsecret \
      ANDSV_ENCRYPTION_KEY=$(python3 -c "print('a'*64)") \
      node --experimental-strip-types --experimental-sqlite src/index.ts &
    NODE_PATH=/opt/node-tools/node_modules node ../web/dashboard/e2e/full.e2e.cjs
