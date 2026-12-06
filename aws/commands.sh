#!/usr/bin/env bash
set -euo pipefail
python3 - <<'PY'
import json, time, urllib.request
API="https://d1yiq28wlvp26a.cloudfront.net"
def call(method,path,body=None,token=None):
    req=urllib.request.Request(API+path,method=method,data=json.dumps(body).encode() if body else None,
      headers={"content-type":"application/json",**({"authorization":f"Bearer {token}"} if token else {})})
    with urllib.request.urlopen(req,timeout=30) as r: return r.status,json.load(r)
email=f"sync-test-{int(time.time())}@example.com"
s,signup=call("POST","/v1/accounts",{"email":email,"password":"SyncTest-pass-123"})
print("signup",s)
at=signup["token"]
s,dev=call("POST","/v1/devices",{"name":"AWS sync test"},at)
print("device",s,dev["deviceId"])
s,pair=call("POST","/v1/pairing",{"pairCode":dev["pairCode"],"deviceName":"AWS sync test","platform":"android","appVersion":"test","consentAcceptedAt":"2026-12-06T17:15:00.000Z"})
print("pairing",s)
dt=pair["deviceToken"]
s,ev=call("POST","/v1/events/batch",{"events":[{"clientId":"aws-sync-1","kind":"message","capturedAt":"2026-12-06T17:15:00.000Z","payload":{"app":"test","conversation":"Sync","direction":"in","text":"hello aws mirror"}}]},dt)
print("event",s,ev)
s,read=call("GET",f"/v1/devices/{dev['deviceId']}/events?kind=message",token=at)
print("readback",s,len(read.get("events",[])),read["events"][0]["payload"]["text"])
PY
echo "== s3 =="
aws s3 ls s3://andsv-backup-469465348824/ --region eu-north-1
curl -sS -w '\nHTTP:%{http_code}\n' https://d1yiq28wlvp26a.cloudfront.net/health
