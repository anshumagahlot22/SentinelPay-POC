#!/usr/bin/env bash
# Shared helpers for the demo scripts. Needs: curl, jq, openssl, docker (for 09 and 10).
# Start the stack first:  docker compose up --build   (with JWT_SECRET and DB_PASSWORD in .env)
set -euo pipefail

GATEWAY="${GATEWAY:-http://localhost:8080}"
BANK="${BANK:-http://127.0.0.1:8085}"          # mock bank control port (bound to 127.0.0.1 only)
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

bold()  { printf '\n\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
pass()  { printf '  \033[32mPASS\033[0m %s\n' "$*"; }
fail()  { printf '  \033[31mFAIL\033[0m %s\n' "$*"; exit 1; }
expect_eq() { [[ "$1" == "$2" ]] && pass "$3 ($1)" || fail "$3: expected $2, got $1"; }
uuid()  { cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen | tr 'A-Z' 'a-z'; }
now_ms() { date +%s%3N; }

# login <username> <password>  -> prints the access token
login() {
  curl -s -X POST "$GATEWAY/api/v1/auth/login" -H 'Content-Type: application/json' \
    -d "{\"username\":\"$1\",\"password\":\"$2\"}" | jq -r '.accessToken'
}
user_token()  { login user  'User@123456'; }
admin_token() { login admin 'Admin@123456'; }

# register_user -> creates a fresh USER and prints its token
register_user() {
  local name="demo$(date +%s%N | tail -c 7)"
  curl -s -o /dev/null -X POST "$GATEWAY/api/v1/auth/register" -H 'Content-Type: application/json' \
    -d "{\"username\":\"$name\",\"email\":\"$name@example.com\",\"password\":\"Demo@123456\"}"
  login "$name" 'Demo@123456'
}

# pay <token> <idempotency-key> <amount> [cardToken]  -> prints "<http status> <json body>"
pay() {
  local card="${4:-tok_demo_4242}"
  curl -s -w '\n%{http_code}\n' -X POST "$GATEWAY/api/v1/payments" \
    -H "Authorization: Bearer $1" -H "Idempotency-Key: $2" -H 'Content-Type: application/json' \
    -H "X-Correlation-Id: demo-$(uuid | cut -c1-8)" \
    -d "{\"merchantOrderId\":\"ORD-$(date +%s)\",\"amount\":$3,\"currency\":\"USD\",
         \"paymentMethod\":{\"type\":\"CARD\",\"cardToken\":\"$card\",\"last4\":\"4242\",\"brand\":\"VISA\"}}" \
    | { read -r body || true; read -r code || true; echo "$code $body"; }
}
status_of() { echo "${1%% *}"; }
body_of()   { echo "${1#* }"; }

# ledger_count <admin-token> <paymentId>
ledger_count() {
  curl -s "$GATEWAY/api/v1/ledger/entries?paymentId=$2" -H "Authorization: Bearer $1" | jq '.content | length'
}
# wait_for_ledger <admin-token> <paymentId> <count>  (the event travels outbox -> Kafka -> ledger)
wait_for_ledger() {
  for _ in $(seq 1 40); do
    [[ "$(ledger_count "$1" "$2")" == "$3" ]] && return 0
    sleep 0.5
  done
  return 1
}

bank_status()   { curl -s "$BANK/api/v1/bank/admin/behavior"; }
bank_approved() { bank_status | jq '.chargesApproved'; }
set_bank()      { curl -s -o /dev/null -X PUT "$BANK/api/v1/bank/admin/behavior" -H 'Content-Type: application/json' \
                    -d "{\"mode\":\"$1\",\"delayMs\":${2:-10000}}"; }
circuit_state() {
  curl -s "$GATEWAY/api/v1/admin/payment/circuitbreakers" -H "Authorization: Bearer $1" \
    | jq -r '.circuitBreakers.bank.state'
}

# jwt <payload-json> <secret>  -> an HS256 token (used to build an expired token in demo 02)
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
jwt() {
  local header payload sig
  header=$(printf '{"alg":"HS256","typ":"JWT"}' | b64url)
  payload=$(printf '%s' "$1" | b64url)
  sig=$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -hmac "$2" -binary | b64url)
  printf '%s.%s.%s' "$header" "$payload" "$sig"
}
jwt_secret() { grep -E '^JWT_SECRET=' "$ROOT/.env" | cut -d= -f2-; }
