#!/usr/bin/env bash
# Scenario 4: retrying with the same Idempotency-Key returns the same payment; one charge, one ledger entry.
source "$(dirname "$0")/lib.sh"
bold "4. Sequential retry with the same Idempotency-Key"
USER=$(user_token); ADMIN=$(admin_token); KEY=$(uuid)
set_bank SUCCESS
BEFORE=$(bank_approved)
R1=$(pay "$USER" "$KEY" 49.99); R2=$(pay "$USER" "$KEY" 49.99); R3=$(pay "$USER" "$KEY" 49.99)
P1=$(body_of "$R1" | jq -r .paymentId)
info "statuses: $(status_of "$R1") then $(status_of "$R2"), $(status_of "$R3") (201 first, 200 for replays)"
expect_eq "$(body_of "$R2" | jq -r .paymentId)" "$P1" "second call returns the same payment"
expect_eq "$(body_of "$R3" | jq -r .paymentId)" "$P1" "third call returns the same payment"
expect_eq "$(( $(bank_approved) - BEFORE ))" 1 "bank charges"
wait_for_ledger "$ADMIN" "$P1" 1 && sleep 2
expect_eq "$(ledger_count "$ADMIN" "$P1")" 1 "ledger entries"
