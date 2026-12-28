#!/usr/bin/env bash
# addchatgpt 1798482818.9222236
set -uo pipefail
cat > /tmp/ssm-params.json << 'JSONEOF'
{"commands": ["cat > /tmp/addchatgpt.cjs << 'EOF'\n\nconst { DatabaseSync } = require('node:sqlite');\nconst db = new DatabaseSync('/opt/andsv/andsv.db');\nconst DEV='7f98f21c-a5bc-428d-b83a-99849549d4b3';\nconst row = db.prepare('SELECT capture_settings FROM devices WHERE id=?').get(DEV);\nconsole.log('BEFORE', row.capture_settings);\nlet cfg = {};\ntry { cfg = JSON.parse(row.capture_settings || '{}'); } catch(e) { cfg = {}; }\nconst defaults = ['com.whatsapp','com.whatsapp.w4b','org.telegram.messenger','com.facebook.orca','com.facebook.lite','com.instagram.android','com.snapchat.android','com.zhiliaoapp.musically','com.ss.android.ugc.trill','org.thoughtcrime.securesms'];\nconst current = (cfg.reader && Array.isArray(cfg.reader.apps) && cfg.reader.apps.length) ? cfg.reader.apps : defaults;\nconst apps = [...new Set([...current, 'com.openai.chatgpt'])];\ncfg.reader = { ...(cfg.reader||{}), apps };\ncfg.version = (Number.isInteger(cfg.version) ? cfg.version : 0) + 1;\ndb.prepare('UPDATE devices SET capture_settings=? WHERE id=?').run(JSON.stringify(cfg), DEV);\nconst after = db.prepare('SELECT capture_settings FROM devices WHERE id=?').get(DEV);\nconsole.log('AFTER', after.capture_settings);\nEOF", "/usr/local/bin/node --experimental-sqlite /tmp/addchatgpt.cjs"]}
JSONEOF
CMD_ID=$(aws ssm send-command --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript \
  --parameters file:///tmp/ssm-params.json \
  --query 'Command.CommandId' --output text --region eu-north-1)
sleep 40
aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id i-08b3690e102705963 \
  --query '{Status:Status,Output:StandardOutputContent,Error:StandardErrorContent}' --output json --region eu-north-1
