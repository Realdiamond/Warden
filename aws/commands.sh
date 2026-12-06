#!/usr/bin/env bash
set -euo pipefail
REGION=us-east-2
BUCKET=andsv-backup-469465348824
echo "== plan =="
aws freetier get-account-plan-state --region "$REGION" || true

echo "== bucket =="
if aws s3api head-bucket --bucket "$BUCKET" 2>/dev/null; then
  echo "bucket exists: $BUCKET"
else
  aws s3api create-bucket --bucket "$BUCKET" --region "$REGION" \
    --create-bucket-configuration LocationConstraint="$REGION"
  aws s3api put-public-access-block --bucket "$BUCKET" \
    --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  echo "bucket created: $BUCKET"
fi

echo "== instance =="
EXISTING=$(aws ec2 describe-instances --region "$REGION" \
  --filters "Name=tag:Name,Values=andsv-backup" "Name=instance-state-name,Values=pending,running,stopping,stopped" \
  --query 'Reservations[].Instances[].InstanceId' --output text)
if [ -n "$EXISTING" ]; then
  echo "instance exists: $EXISTING"
  aws ec2 describe-instances --region "$REGION" --instance-ids $EXISTING \
    --query 'Reservations[].Instances[].{Id:InstanceId,Type:InstanceType,State:State.Name,PublicIp:PublicIpAddress}'
  exit 0
fi

SG=$(aws ec2 describe-security-groups --region "$REGION" \
  --filters "Name=group-name,Values=andsv-backup-sg" \
  --query 'SecurityGroups[0].GroupId' --output text)
if [ "$SG" = "None" ] || [ -z "$SG" ]; then
  SG=$(aws ec2 create-security-group --region "$REGION" \
    --group-name andsv-backup-sg --description "Andsv backup test API" \
    --query GroupId --output text)
  aws ec2 authorize-security-group-ingress --region "$REGION" --group-id "$SG" \
    --protocol tcp --port 4000 --cidr 0.0.0.0/0
fi
echo "security group: $SG"

AMI=$(aws ec2 describe-images --region "$REGION" --owners amazon \
  --filters "Name=name,Values=al2023-ami-2023*-arm64" "Name=state,Values=available" \
  --query 'sort_by(Images,&CreationDate)[-1].ImageId' --output text)
echo "ami: $AMI"

cat > /tmp/userdata.sh <<'EOS'
#!/bin/bash
set -eux
dnf install -y git tar xz
curl -fsSL https://nodejs.org/dist/v22.14.0/node-v22.14.0-linux-arm64.tar.xz -o /tmp/node.tar.xz
tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1
corepack enable
id andsv || useradd -m andsv
git clone --depth 1 --branch andsv https://github.com/Realdiamond/Warden.git /opt/andsv
cd /opt/andsv
corepack pnpm install --filter @andsv/api --filter @andsv/shared || corepack pnpm install
if [ ! -f /etc/andsv.env ]; then
  umask 077
  printf 'PORT=4000\nHOST=0.0.0.0\nANDSV_DB=/opt/andsv/andsv.db\nANDSV_JWT_SECRET=%s\nANDSV_ENCRYPTION_KEY=%s\n' \
    "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > /etc/andsv.env
fi
chown -R andsv:andsv /opt/andsv
cat > /etc/systemd/system/andsv-api.service <<'UNIT'
[Unit]
Description=Andsv API (AWS backup/test)
After=network.target
[Service]
User=andsv
WorkingDirectory=/opt/andsv/services/api
EnvironmentFile=/etc/andsv.env
ExecStart=/usr/local/bin/node --experimental-strip-types --experimental-sqlite src/index.ts
Restart=always
RestartSec=5
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now andsv-api
EOS

INSTANCE=$(aws ec2 run-instances --region "$REGION" \
  --image-id "$AMI" --instance-type t4g.micro \
  --security-group-ids "$SG" \
  --block-device-mappings '[{"DeviceName":"/dev/xvda","Ebs":{"VolumeSize":20,"VolumeType":"gp3","DeleteOnTermination":true}}]' \
  --user-data file:///tmp/userdata.sh \
  --tag-specifications 'ResourceType=instance,Tags=[{Key=Name,Value=andsv-backup}]' \
  --query 'Instances[0].InstanceId' --output text)
echo "instance created: $INSTANCE"
aws ec2 wait instance-running --region "$REGION" --instance-ids "$INSTANCE"
aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE" \
  --query 'Reservations[].Instances[].{Id:InstanceId,Type:InstanceType,State:State.Name,PublicIp:PublicIpAddress}'
echo "Note: API installs on first boot; health check http://<PublicIp>:4000/health after a few minutes."
