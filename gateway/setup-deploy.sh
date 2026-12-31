#!/usr/bin/env bash
# One-time setup using an existing authenticated Wrangler CLI.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
for bin in node openssl wrangler; do command -v "$bin" >/dev/null || { printf 'Missing %s\n' "$bin" >&2; exit 1; }; done
wrangler whoami
public=""
if command -v gh >/dev/null; then public="$(gh variable get ARIA_MB_INDEX_PUBLIC_KEY_BASE64 -R jssantogit/Aria 2>/dev/null || true)"; fi
if [[ -z "$public" ]]; then read -rp "Public ARIA_MB_INDEX_PUBLIC_KEY_BASE64: " public; fi
read -rp "Choose an independent Aria Index username: " user
read -rsp "Choose a unique, long Aria Index password: " pass; printf '\n'
read -rsp "GitHub fine-grained Aria-Index Contents Read token: " token; printf '\n'
key="$(openssl rand -hex 32)"
file="$(mktemp)"
log="$(mktemp)"
trap 'rm -f "$file" "$log"; unset key pass token' EXIT
ARIA_INDEX_GATEWAY_READ_TOKEN="$token" ARIA_INDEX_LOGIN_USERNAME="$user" ARIA_INDEX_LOGIN_PASSWORD="$pass" \
ARIA_INDEX_SESSION_KEY="$key" ARIA_MB_INDEX_PUBLIC_KEY_BASE64="$public" node prepare-secrets.mjs "$file"
unset token key
printf 'Deploying gateway via existing Wrangler login…\n'
wrangler deploy --config wrangler.jsonc --secrets-file "$file" >"$log" 2>&1 || { printf 'Deployment failed. Confirm Wrangler supports --secrets-file and account is authenticated.\n' >&2; exit 1; }
rm -f "$file"
url="$(grep -oE 'https://aria-index-gateway\.[a-z0-9-]+\.workers\.dev' "$log" | sort -u)"
[[ "$url" =~ ^https://aria-index-gateway\.[a-z0-9-]+\.workers\.dev$ ]] || { printf 'Deployment origin not verified.\n' >&2; exit 1; }
for i in 1 2 3 4 5; do if curl -fsS --max-time 8 "$url/healthz" >/dev/null; then break; fi; sleep 5; done
ARIA_INDEX_LOGIN_USERNAME="$user" ARIA_INDEX_LOGIN_PASSWORD="$pass" ARIA_MB_INDEX_PUBLIC_KEY_BASE64="$public" node smoke.mjs "$url"
printf 'Gateway verified: %s\nOnly send the public gateway URL; keep the password private.\n' "$url"
