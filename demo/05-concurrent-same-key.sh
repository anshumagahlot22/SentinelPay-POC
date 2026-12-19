#!/usr/bin/env bash
# Scenario 5: 20 concurrent requests with one Idempotency-Key -> exactly one charge.
source "$(dirname "$0")/lib.sh"
bold "5. 20 concurrent requests, same Idempotency-Key"
USER=$(user_token); ADMIN=$(admin_token); KEY=$(uuid)
set_bank SUCCESS
BEFORE=$(bank_approved)
OUT=$(mktemp)
export -f pay status_of body_of uuid; export GATEWAY
seq 1 20 | xargs -P 20 -I{} bash -c "pay '$USER' '$KEY' 75.00" > "$OUT"
info "status codes: $(cut -d' ' -f1 "$OUT" | sort | uniq -c | tr '\n' ' ')"
info "(409 IDEMPOTENCY_REQUEST_IN_PROGRESS means: the first request is still running, retry shortly)"
IDS=$(cut -d' ' -f2- "$OUT" | jq -r '.paymentId // empty' | sort -u)
expect_eq "$(echo "$IDS" | grep -c .)" 1 "distinct payment IDs returned"
expect_eq "$(( $(bank_approved) - BEFORE ))" 1 "bank charges"
wait_for_ledger "$ADMIN" "$IDS" 1 && sleep 2
expect_eq "$(ledger_count "$ADMIN" "$IDS")" 1 "ledger entries"
rm -f "$OUT"
