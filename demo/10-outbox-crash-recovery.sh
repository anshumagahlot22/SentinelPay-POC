#!/usr/bin/env bash
# Scenario 10: the payment commits, the service dies before publishing; the event still arrives
# after restart (transactional outbox).
source "$(dirname "$0")/lib.sh"
bold "10. Crash after DB commit, before publish"
USER=$(user_token); ADMIN=$(admin_token)
set_bank SUCCESS
info "stopping Kafka so the publisher cannot send"
docker stop sentinelpay-kafka > /dev/null
R=$(pay "$USER" "$(uuid)" 64.00); PID=$(body_of "$R" | jq -r .paymentId)
expect_eq "$(status_of "$R")" 201 "payment committed while Kafka is down"
info "outbox row: $(docker exec sentinelpay-postgres psql -U "${DB_USERNAME:-sentinelpay}" -d sentinelpay_payment -tAc \
  "SELECT 'processed=' || processed || ' attempts=' || publish_attempts FROM outbox WHERE aggregate_id = '$PID'")"

info "killing payment-service (no graceful shutdown), then starting Kafka and the service again"
docker kill sentinelpay-payment > /dev/null
docker start sentinelpay-kafka > /dev/null
until docker exec sentinelpay-kafka kafka-broker-api-versions --bootstrap-server localhost:29092 > /dev/null 2>&1; do sleep 2; done
docker start sentinelpay-payment > /dev/null
info "waiting for the event to reach the ledger..."
for _ in $(seq 1 60); do [[ "$(ledger_count "$ADMIN" "$PID")" == 1 ]] && break; sleep 2; done
expect_eq "$(ledger_count "$ADMIN" "$PID")" 1 "ledger entries after restart"
