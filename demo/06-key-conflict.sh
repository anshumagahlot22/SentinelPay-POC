#!/usr/bin/env bash
# Scenario 6: same Idempotency-Key with a different payload -> 409 Conflict.
source "$(dirname "$0")/lib.sh"
bold "6. Same key, different payload"
USER=$(user_token); KEY=$(uuid)
set_bank SUCCESS
R1=$(pay "$USER" "$KEY" 10.00)
R2=$(pay "$USER" "$KEY" 99.00)
expect_eq "$(status_of "$R1")" 201 "first request"
expect_eq "$(status_of "$R2")" 409 "same key, new amount"
info "body: $(body_of "$R2" | jq -c '{errorCode, message}')"
