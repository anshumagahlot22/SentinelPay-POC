#!/usr/bin/env bash
# Scenario 11: a burst of 50 requests from one user -> some get 429 from the gateway.
source "$(dirname "$0")/lib.sh"
bold "11. Burst of 50 requests from one user"
USER=$(user_token)
OUT=$(mktemp)
seq 1 50 | xargs -P 50 -I{} curl -s -o /dev/null -w '%{http_code}\n' "$GATEWAY/api/v1/payments" \
  -H "Authorization: Bearer $USER" > "$OUT"
info "status codes: $(sort "$OUT" | uniq -c | tr '\n' ' ')"
LIMITED=$(grep -c 429 "$OUT" || true)
(( LIMITED > 0 )) && pass "$LIMITED requests got 429" || fail "no request was rate limited"
BODY=$(for _ in $(seq 1 30); do curl -s "$GATEWAY/api/v1/payments" -H "Authorization: Bearer $USER"; echo; done \
  | grep -m1 RATE_LIMIT_EXCEEDED || true)
info "429 body: $(echo "$BODY" | jq -c '{status, errorCode, message}')"
rm -f "$OUT"
