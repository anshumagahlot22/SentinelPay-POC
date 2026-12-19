#!/usr/bin/env bash
# Scenario 2: no token, an expired token and a tampered token are all stopped at the gateway (401).
source "$(dirname "$0")/lib.sh"
bold "2. No, expired and tampered JWT -> 401 at the gateway"
code() { curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/api/v1/payments" "$@"; }
expect_eq "$(code)" 401 "no token"

SECRET=$(jwt_secret)
EXPIRED=$(jwt "{\"sub\":\"user\",\"userId\":\"$(uuid)\",\"roles\":[\"ROLE_USER\"],\"iat\":1700000000,\"exp\":1700000900}" "$SECRET")
expect_eq "$(code -H "Authorization: Bearer $EXPIRED")" 401 "expired token (correctly signed)"

GOOD=$(user_token)
TAMPERED="${GOOD%.*}.$(printf 'forged' | b64url)"
expect_eq "$(code -H "Authorization: Bearer $TAMPERED")" 401 "tampered signature"
info "body: $(curl -s "$GATEWAY/api/v1/payments" | jq -c '{status, errorCode, correlationId}')"
