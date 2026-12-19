#!/usr/bin/env bash
# Scenario 9: the same Kafka event delivered twice more -> still one ledger entry.
source "$(dirname "$0")/lib.sh"
bold "9. Duplicate Kafka event"
USER=$(user_token); ADMIN=$(admin_token)
set_bank SUCCESS
R=$(pay "$USER" "$(uuid)" 33.00); PID=$(body_of "$R" | jq -r .paymentId)
wait_for_ledger "$ADMIN" "$PID" 1 || fail "first entry did not arrive"
pass "payment $PID has its ledger entry"

EVENT=$(docker exec sentinelpay-kafka kafka-console-consumer --bootstrap-server localhost:29092 \
  --topic payment-events --from-beginning --timeout-ms 8000 2>/dev/null | grep "$PID" | head -1)
[[ -n "$EVENT" ]] || fail "could not read the event back from Kafka"
info "re-publishing event $(echo "$EVENT" | jq -r .eventId) twice"
for _ in 1 2; do
  printf '%s|%s\n' "$PID" "$EVENT" | docker exec -i sentinelpay-kafka kafka-console-producer \
    --bootstrap-server localhost:29092 --topic payment-events --property parse.key=true --property 'key.separator=|'
done
sleep 4
expect_eq "$(ledger_count "$ADMIN" "$PID")" 1 "ledger entries after 2 duplicates"
docker logs sentinelpay-ledger 2>&1 | grep -i duplicate | tail -2 | sed 's/^/  log: /'
