#!/usr/bin/env bash
# Runs the 11 scenarios in order. 07, 08 and 10 change the bank or stop containers, so they
# run after the others and wait for recovery.
set -euo pipefail
cd "$(dirname "$0")"
for s in 01 02 03 04 05 06 09 11 07 08 10; do
  ./"$s"-*.sh
  [[ "$s" == 08 ]] && { echo "  (waiting 12s for the circuit to recover)"; sleep 12; }
  [[ "$s" == 11 ]] && sleep 3   # let the rate-limit bucket refill
done
printf '\nAll scenarios passed.\n'
