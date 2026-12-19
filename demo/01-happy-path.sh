#!/usr/bin/env bash
# Scenario 1: a valid payment is captured (201) and one ledger entry appears.
source "$(dirname "$0")/lib.sh"
bold "1. Happy path: payment with a valid JWT"
USER=$(user_token); ADMIN=$(admin_token)
set_bank SUCCESS
R=$(pay "$USER" "$(uuid)" 120.00)
expect_eq "$(status_of "$R")" 201 "HTTP status"
expect_eq "$(body_of "$R" | jq -r .status)" CAPTURED "payment status"
info "masked card: $(body_of "$R" | jq -r .maskedCard)  (no card token in the response)"
PID=$(body_of "$R" | jq -r .paymentId)
wait_for_ledger "$ADMIN" "$PID" 1 && pass "one ledger entry for $PID" || fail "ledger entry did not arrive"
curl -s "$GATEWAY/api/v1/ledger/entries?paymentId=$PID" -H "Authorization: Bearer $ADMIN" \
  | jq -c '.content[] | {entryType, amount, currency, recordedAt}'
