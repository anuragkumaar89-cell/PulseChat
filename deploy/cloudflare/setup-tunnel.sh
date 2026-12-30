#!/usr/bin/env bash
# Automated setup script for deploying PulseChat behind Cloudflare Tunnel (Ubuntu / AWS EC2)
# Usage: chmod +x setup-tunnel.sh && ./setup-tunnel.sh pulsechat.yourdomain.com pulsechat-tunnel

set -euo pipefail

DOMAIN="${1:-}"
TUNNEL_NAME="${2:-pulsechat-tunnel}"

if [[ -z "$DOMAIN" ]]; then
  echo "Usage: $0 <public-hostname> [tunnel-name]"
  echo "Example: $0 pulsechat.example.com pulsechat-tunnel"
  exit 1
fi

echo "[1/5] Installing cloudflared..."
if ! command -v cloudflared >/dev/null 2>&1; then
  curl -fsSL https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64.deb -o /tmp/cloudflared.deb
  sudo dpkg -i /tmp/cloudflared.deb
  rm -f /tmp/cloudflared.deb
fi
cloudflared --version

echo "[2/5] Authenticate with your Cloudflare account (opens browser URL)..."
cloudflared tunnel login

echo "[3/5] Creating tunnel '${TUNNEL_NAME}'..."
cloudflared tunnel create "${TUNNEL_NAME}"
TUNNEL_ID="$(cloudflared tunnel list | awk -v name="$TUNNEL_NAME" '$2 == name {print $1}')"

if [[ -z "$TUNNEL_ID" ]]; then
  echo "Failed to resolve tunnel ID for ${TUNNEL_NAME}"
  exit 1
fi

echo "[4/5] Writing /etc/cloudflared/config.yml and routing DNS ${DOMAIN}..."
sudo mkdir -p /etc/cloudflared
sudo cp "${HOME}/.cloudflared/${TUNNEL_ID}.json" "/etc/cloudflared/${TUNNEL_ID}.json"
sudo chmod 600 "/etc/cloudflared/${TUNNEL_ID}.json"

sudo tee /etc/cloudflared/config.yml >/dev/null <<EOF
tunnel: ${TUNNEL_ID}
credentials-file: /etc/cloudflared/${TUNNEL_ID}.json

ingress:
  - hostname: ${DOMAIN}
    service: http://127.0.0.1:8080
    originRequest:
      connectTimeout: 10s
      keepAliveTimeout: 90s
  - service: http_status:404
EOF

cloudflared tunnel route dns "${TUNNEL_NAME}" "${DOMAIN}"

echo "[5/5] Installing & starting cloudflared systemd service..."
sudo cloudflared service install
sudo systemctl enable --now cloudflared
sudo systemctl status cloudflared --no-pager

echo "Done! Verify WSS upgrade at: https://${DOMAIN}/api/health"
