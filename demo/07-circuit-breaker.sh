#!/usr/bin/env bash
# Scenario 7: the bank goes down -> the circuit opens, calls fail fast (503), then it recovers:
# CLOSED -> OPEN -> HALF_OPEN -> CLOSED.
source "$(dirname "$0")/lib.sh"
bold "7. Circuit breaker: bank down, then recovers"
USER=$(user_token); ADMIN=$(admin_token)
set_bank SUCCESS; pay "$USER" "$(uuid)" 1.00 > /dev/null
info "state at start: $(circuit_state "$ADMIN")"

set_bank DOWN
info "bank set to DOWN; each payment tries 3 times (1 call + 2 retries)"
for i in 1 2; do
  R=$(pay "$USER" "$(uuid)" 5.00)
  info "payment $i: HTTP $(status_of "$R") $(body_of "$R" | jq -r .errorCode)"
done
expect_eq "$(circuit_state "$ADMIN")" OPEN "circuit state"

HITS=$(bank_status | jq .requestsReceived)
T0=$(now_ms); R=$(pay "$USER" "$(uuid)" 5.00); T1=$(now_ms)
info "while OPEN: HTTP $(status_of "$R") in $((T1 - T0)) ms, bank calls added: $(( $(bank_status | jq .requestsReceived) - HITS ))"
expect_eq "$(status_of "$R")" 503 "fast fail while open"

set_bank SUCCESS
info "bank back to SUCCESS; the circuit waits 10s before letting trial calls through"
for _ in $(seq 1 30); do [[ "$(circuit_state "$ADMIN")" == HALF_OPEN ]] && break; sleep 1; done
expect_eq "$(circuit_state "$ADMIN")" HALF_OPEN "circuit state after the wait"
for i in 1 2 3; do pay "$USER" "$(uuid)" 5.00 > /dev/null; done
expect_eq "$(circuit_state "$ADMIN")" CLOSED "circuit state after 3 good trial calls"
info "transitions: $(curl -s "$GATEWAY/api/v1/admin/payment/circuitbreakerevents/bank" -H "Authorization: Bearer $ADMIN" \
  | jq -r '[.circuitBreakerEvents[] | select(.type=="STATE_TRANSITION") | .stateTransition] | join(", ")')"
