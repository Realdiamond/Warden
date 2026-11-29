# Dashboard end-to-end test

Drives the real built dashboard against a local API, seeding ~1200 chat
messages, and asserts: chats load (conversations grouped), the layout fits a
390px phone with no horizontal overflow, opening a chat updates the URL, and
Back returns to the chat list.

Run:

    cd web/dashboard && npm run build
    cd ../../services/api
    PORT=4100 ANDSV_DB=:memory: ANDSV_JWT_SECRET=testsecret \
      ANDSV_ENCRYPTION_KEY=$(python3 -c "print('a'*64)") \
      node --experimental-strip-types --experimental-sqlite src/index.ts &
    NODE_PATH=/opt/node-tools/node_modules node ../web/dashboard/e2e/chats.e2e.cjs
