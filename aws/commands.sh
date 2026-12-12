#!/usr/bin/env bash
# Nightly backup check: cron/timers, DB size, media dir, tools (read-only)
# run: 1797066664.368
set -euo pipefail
cat > /tmp/aws_copy.js <<'EOF_NODE_7F3A'

const { execSync } = require("node:child_process");
const { DatabaseSync } = require("node:sqlite");
const out = {};
function sh(name, cmd) {
  try {
    const s = execSync(cmd, { encoding: "utf8", timeout: 30000, stdio: ["ignore", "pipe", "pipe"] });
    out[name] = { ok: true, out: s.slice(0, 3000) };
  } catch (e) {
    out[name] = { ok: false, out: String((e.stdout || "")).slice(0, 3000), err: String((e.stderr || e.message || e)).slice(0, 1000) };
  }
}
sh("db_files", "ls -lh /opt/andsv/andsv.db /opt/andsv/andsv.db-wal /opt/andsv/andsv.db-shm 2>&1");
sh("disk", "df -h / /tmp /opt 2>&1; echo ---; du -sh /opt/andsv 2>&1");
sh("opt_list", "ls -la /opt/andsv/ 2>&1 | head -30");
sh("service", "systemctl is-active andsv-api 2>&1; systemctl is-enabled andsv-api 2>&1; echo ---; cat /etc/systemd/system/andsv-api.service 2>&1");
sh("timers", "systemctl list-timers --all --no-pager 2>&1 | head -40");
sh("cron_root", "crontab -l 2>&1; echo ---; crontab -l -u andsv 2>&1; echo ---; ls /etc/cron.d/ /etc/cron.daily/ /etc/cron.hourly/ 2>&1");
sh("media_dir", "ls -ld /tmp/andsv-media-dev 2>&1; du -sh /tmp/andsv-media-dev 2>&1; find /tmp/andsv-media-dev -type f 2>/dev/null | wc -l; echo ---; du -sh /tmp/andsv-media-dev/media/* 2>/dev/null | head");
sh("tools", "which sqlite3 aws node rsync gzip 2>&1; sqlite3 --version 2>&1; node --version 2>&1; aws --version 2>&1 | head -2");
sh("env_names", "ls -l /etc/andsv.env 2>&1; grep -o '^[A-Z0-9_]*=' /etc/andsv.env 2>&1");
sh("backup_files", "find /opt /root /home /etc /usr/local/bin -maxdepth 3 -iname '*backup*' 2>/dev/null | head -20; echo ---; ls /opt/andsv/services/api 2>&1");
sh("volumes", "lsblk 2>&1; echo ---; ls -la / 2>&1 | head -25");
sh("s3_from_ec2", "aws s3 ls s3://andsv-backup-469465348824/ --region eu-north-1 2>&1 | head -20");
try {
  const db = new DatabaseSync("/opt/andsv/andsv.db", { readOnly: true });
  db.exec("PRAGMA busy_timeout = 60000;");
  const total = db.prepare("SELECT COUNT(*) AS n FROM events").get();
  const byKind = db.prepare("SELECT kind, COUNT(*) AS n FROM events GROUP BY kind ORDER BY n DESC").all();
  const media = db.prepare("SELECT COUNT(*) AS n FROM events WHERE kind='media'").get();
  const accts = db.prepare("SELECT COUNT(*) AS n FROM accounts").get();
  const devs = db.prepare("SELECT COUNT(*) AS n FROM devices").get();
  const pragma = db.prepare("PRAGMA page_count").get();
  const pageSize = db.prepare("PRAGMA page_size").get();
  const latest = db.prepare("SELECT MAX(received_at) AS latest_received, MAX(captured_at) AS latest_captured FROM events").get();
  out["db_counts"] = { ok: true, out: JSON.stringify({ total: total.n, by_kind: byKind, media: media.n, accounts: accts.n, devices: devs.n, page_count: pragma.page_count, page_size: pageSize.page_size, latest }) };
} catch (e) {
  out["db_counts"] = { ok: false, err: String((e && e.message) || e).slice(0, 500) };
}
console.log("BACKUP_CHECK " + JSON.stringify(out));

EOF_NODE_7F3A
B64=$(base64 -w0 /tmp/aws_copy.js)
CMD=$(aws ssm send-command --region eu-north-1 --instance-ids i-08b3690e102705963 --document-name AWS-RunShellScript --parameters 'commands=["export HOME=/root","echo '$B64' | base64 -d > /tmp/aws_copy.js","node /tmp/aws_copy.js 2>/dev/null"]' --query 'Command.CommandId' --output text)
for i in $(seq 1 12); do
  sleep 5
  OUT=$(aws ssm get-command-invocation --region eu-north-1 --command-id "$CMD" --instance-id i-08b3690e102705963 --query '{Status:Status,Output:StandardOutputContent}' --output json)
  echo "$OUT" | grep -q '"Status": "Success"' && { echo "$OUT"; exit 0; }
done
echo "$OUT"
