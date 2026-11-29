#!/usr/bin/env bash
set -euo pipefail

if [[ ${EUID} -ne 0 ]]; then
  echo "Run with sudo: sudo bash deploy/oracle/bootstrap.sh <https-domain>"
  exit 1
fi

DOMAIN="${1:-}"
if [[ -z "${DOMAIN}" || ! "${DOMAIN}" =~ ^[A-Za-z0-9.-]+$ ]]; then
  echo "Usage: sudo bash deploy/oracle/bootstrap.sh <https-domain>"
  echo "Example: sudo bash deploy/oracle/bootstrap.sh 203-0-113-10.sslip.io"
  exit 2
fi

REPO_URL="https://github.com/vilasshinde-tech/callconnectAI.git"
APP_DIR="/opt/callconnect-ai"

apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y ca-certificates curl git openssl docker.io docker-compose-v2
systemctl enable --now docker

if [[ -d "${APP_DIR}/.git" ]]; then
  git -C "${APP_DIR}" pull --ff-only
else
  git clone --depth 1 "${REPO_URL}" "${APP_DIR}"
fi

install -d -m 0750 /etc/callconnect-ai /var/lib/callconnect-ai
chmod 0750 /var/lib/callconnect-ai

if [[ ! -f /etc/callconnect-ai/backend.env ]]; then
  DEVICE_TOKEN="$(openssl rand -hex 32)"
  ADMIN_TOKEN="$(openssl rand -hex 32)"
  cat > /etc/callconnect-ai/backend.env <<EOF
NODE_ENV=production
HOST=0.0.0.0
PORT=8787
DATABASE_PATH=/var/lib/callconnect-ai/callconnect.sqlite
DEVICE_API_TOKEN=${DEVICE_TOKEN}
ADMIN_API_TOKEN=${ADMIN_TOKEN}
PLAY_PACKAGE_NAME=com.callconnectai.app
PLAY_SUBSCRIPTION_PRODUCT_ID=callconnectai_premium_monthly
RESEND_API_KEY=
EMAIL_FROM=
PLAY_SERVICE_ACCOUNT_JSON=
PUBSUB_OIDC_AUDIENCE=
PUBSUB_OIDC_EMAIL=
WHATSAPP_ACCESS_TOKEN=
WHATSAPP_PHONE_NUMBER_ID=
WHATSAPP_BUSINESS_ACCOUNT_ID=
WHATSAPP_API_VERSION=v27.0
WHATSAPP_TEMPLATE_LANGUAGE=en_US
WHATSAPP_APP_SECRET=
WEBHOOK_VERIFY_TOKEN=
EOF
  chmod 0600 /etc/callconnect-ai/backend.env
fi

printf 'CALLCONNECT_DOMAIN=%s\n' "${DOMAIN}" > /etc/callconnect-ai/compose.env
chmod 0600 /etc/callconnect-ai/compose.env

cd "${APP_DIR}"
docker compose --env-file /etc/callconnect-ai/compose.env -f deploy/oracle/docker-compose.yml up -d --build

echo
echo "CallConnect API is starting at https://${DOMAIN}/health"
echo "SQLite database is stored on the VM at /var/lib/callconnect-ai/callconnect.sqlite"
echo "Private server secrets: /etc/callconnect-ai/backend.env"
echo "Configure Resend and Google Play credentials in that file before enabling email verification or real subscriptions."
