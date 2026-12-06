#!/usr/bin/env bash
aws ec2 describe-instances --region eu-north-1 --instance-ids i-08b3690e102705963 --query 'Reservations[].Instances[].{State:State.Name,PublicIp:PublicIpAddress,Type:InstanceType}'
for i in 1 2 3 4 5 6; do
  echo "attempt $i $(date -u +%H:%M:%S)"
  curl -sS -m 10 -w '\nHTTP:%{http_code}\n' http://13.53.132.232:4000/health && break || sleep 20
done
