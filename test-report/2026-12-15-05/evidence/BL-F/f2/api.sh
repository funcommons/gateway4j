#!/bin/bash
# CLI: api.sh METHOD PATH [JSON_BODY] -> body to stdout (429-aware, server-directed backoff)
TOKEN=$(cat /tmp/gw4j-regress2/BL-F2/token.txt)
API="http://localhost:9301"
METHOD="$1"; PATHARG="$2"; BODY="$3"
attempt=0
while :; do
  IDKEY="blf2-$(date +%s%N)"
  if [ -n "$BODY" ]; then
    RES=$(curl -s -w $'\n%{http_code}' -X "$METHOD" "$API$PATHARG" \
      -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
      -H "Idempotency-Key: $IDKEY" -d "$BODY")
  else
    RES=$(curl -s -w $'\n%{http_code}' -X "$METHOD" "$API$PATHARG" \
      -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')
  fi
  CODE=$(printf '%s' "$RES" | tail -1)
  PAYLOAD=$(printf '%s' "$RES" | sed '$d')
  if [ "$CODE" = "429" ] || printf '%s' "$PAYLOAD" | grep -q '"code":10500'; then
    SEC=$(printf '%s' "$PAYLOAD" | python3 -c "import sys,re; m=re.search(r'请\s*(\d+)\s*秒后重试', sys.stdin.read()); print(m.group(1) if m else 5)" 2>/dev/null)
    SEC=${SEC:-5}
    if [ "$attempt" -ge 3 ]; then echo "RATELIMIT_GIVEUP: $PAYLOAD"; exit 429; fi
    sleep $((SEC + 1))
    attempt=$((attempt + 1))
    continue
  fi
  printf '%s\n' "$PAYLOAD"
  exit 0
done
