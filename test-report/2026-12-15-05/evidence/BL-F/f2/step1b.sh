#!/bin/bash
# D-04: publish child+dispatch, then variant-b request (child clean -> expect 50200 dead-upstream)
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
source "$D/ids.txt" 2>/dev/null || { echo "no ids"; exit 1; }

P1=$("$A" POST "/v1/routes/$CID/publish"); echo "$P1" > "$D/01-d04/publish-child.json"
echo "publish-child: $(printf '%s' "$P1" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('status'), d.get('code'))" 2>/dev/null || echo RAW)"
P2=$("$A" POST "/v1/routes/$DID/publish"); echo "$P2" > "$D/01-d04/publish-dispatch.json"
echo "publish-dispatch: $(printf '%s' "$P2" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('status'), d.get('code'))" 2>/dev/null || echo RAW)"

# wait for config push (poll gateway until new route appears)
sleep 2
ST=$(curl -s -o "$D/01-d04/req-b-body.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2/x")
echo "--- variant b (child clean, no StripPrefix) GET /e2e/blf2/x -> HTTP $ST"
python3 -m json.tool "$D/01-d04/req-b-body.json" 2>/dev/null || cat "$D/01-d04/req-b-body.json"
