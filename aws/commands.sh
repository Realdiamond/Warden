#!/usr/bin/env bash
# retrieve 1798724086.762387
set -uo pipefail
aws ssm list-command-invocations --instance-id i-08b3690e102705963 --details --max-results 5 --region eu-north-1 --query 'CommandInvocations[].{Id:CommandId,Status:Status,Req:RequestedDateTime,Out:CommandPlugins[0].Output}' --output json | head -c 11000
