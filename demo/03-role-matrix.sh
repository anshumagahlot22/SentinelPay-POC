#!/usr/bin/env bash
# Scenario 3: a USER cannot read another user's payment, and cannot refund (403).
source "$(dirname "$0")/lib.sh"
bold "3. Role and ownership checks -> 403"
set_bank SUCCESS
OTHER=$(register_user)
R=$(pay "$OTHER" "$(uuid)" 15.00)
PID=$(body_of "$R" | jq -r .paymentId)
info "another user created payment $PID"

USER=$(user_token)
CODE=$(curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/api/v1/payments/$PID" -H "Authorization: Bearer $USER")
expect_eq "$CODE" 403 "USER reads someone else's payment"

CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/payments/$PID/refunds" \
  -H "Authorization: Bearer $USER" -H 'Content-Type: application/json' -d '{"amount":5.00,"reason":"demo"}')
expect_eq "$CODE" 403 "USER tries an admin refund"

CODE=$(curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/api/v1/ledger/entries" -H "Authorization: Bearer $USER")
expect_eq "$CODE" 403 "USER reads the ledger"

ADMIN=$(admin_token)
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/payments/$PID/refunds" \
  -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' -d '{"amount":5.00,"reason":"demo"}')
expect_eq "$CODE" 201 "ADMIN refunds 5.00 of it"
