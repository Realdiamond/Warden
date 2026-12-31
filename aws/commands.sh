#!/usr/bin/env bash
# retrieve2 1798724132.1217315
set -uo pipefail
aws ssm list-commands --instance-id i-08b3690e102705963 --max-results 8 --region eu-north-1 --query 'Commands[].{Id:CommandId,Status:Status,Req:RequestedDateTime}' --output json
