#!/usr/bin/env bash
# Read-only: show the OIDC trust policy for muse-andsv-github, to see
# which repos may assume it (needed before Andsv work moves repos).
# run: 1797179560.710158
set -euo pipefail
aws iam get-role --role-name muse-andsv-github --query 'Role.{Arn:Arn,Trust:AssumeRolePolicyDocument}' --output json
