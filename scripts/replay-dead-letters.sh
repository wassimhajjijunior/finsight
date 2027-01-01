#!/usr/bin/env bash
# Sends the events of <topic>-dlt back to <topic>. Fix the cause first, or they fail again.
#
# Every consumer receives them, including those that had no problem: they skip duplicates.
# The consumer group remembers what was replayed, so each event is sent back only once.
set -euo pipefail

topic="${1:?usage: scripts/replay-dead-letters.sh <topic>}"

docker compose exec -T kafka bash -c '
  set -o pipefail
  kafka-console-consumer --bootstrap-server localhost:9092 --topic "$1-dlt" \
      --group dead-letter-replay --from-beginning --timeout-ms 10000 \
      --property print.key=true --property key.separator="|" 2>/dev/null |
    tee >(wc -l | sed "s/$/ event(s) sent back to $1/" >&2) |
    kafka-console-producer --bootstrap-server localhost:9092 --topic "$1" \
      --property parse.key=true --property key.separator="|"
' replay "$topic"
