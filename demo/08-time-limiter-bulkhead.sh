#!/usr/bin/env bash
# Scenario 8: the bank answers after 10s -> each call is cut at 3s, and the bulkhead caps how many
# bank calls run at once (extra requests are turned away fast instead of piling up threads).
source "$(dirname "$0")/lib.sh"
bold "8. Slow bank: time limiter and bulkhead"
USER=$(user_token)
set_bank SLOW 10000
T0=$(now_ms); R=$(pay "$USER" "$(uuid)" 3.00); T1=$(now_ms)
info "one payment: HTTP $(status_of "$R") after $((T1 - T0)) ms ($(body_of "$R" | jq -r .errorCode))"
(( T1 - T0 < 4500 )) && pass "cut at about 3s, not 10s" || fail "took $((T1 - T0)) ms"

info "15 payments at once (bulkhead allows 10 concurrent bank calls):"
OUT=$(mktemp)
export -f pay status_of body_of uuid now_ms; export GATEWAY
seq 1 15 | xargs -P 15 -I{} bash -c 'T0=$(now_ms); R=$(pay "'"$USER"'" "$(uuid)" 3.00); echo "$(( $(now_ms) - T0 )) $(status_of "$R")"' > "$OUT"
FAST=$(awk '$1 < 1500' "$OUT" | wc -l); SLOW=$(awk '$1 >= 1500' "$OUT" | wc -l)
info "answered fast (<1.5s, rejected by the bulkhead or the open circuit): $FAST; waited for the 3s limit: $SLOW"
(( SLOW <= 10 )) && pass "never more than 10 requests waited on the bank" || fail "$SLOW requests waited"
rm -f "$OUT"
set_bank SUCCESS
info "bank back to SUCCESS (the circuit may now be OPEN for 10s from these timeouts)"
