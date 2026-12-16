#!/bin/bash
# Nested v2: make L1 the SCG entry (sort_order 4 < L2 5), probe again
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
source "$D/ids.txt"
L1ID=$(grep '^L1ID=' "$D/ids.txt" | cut -d= -f2)
"$A" POST "/v1/routes/$L1ID/offline" > /dev/null && echo "offline l1 ok"
PT=$("$A" PATCH "/v1/routes/$L1ID" '{"sort_order":4}')
echo "patch l1 sort_order: $(printf '%s' "$PT" | python3 -c "import sys,json; print(json.load(sys.stdin).get('sort_order'))" 2>/dev/null)"
"$A" POST "/v1/routes/$L1ID/publish" > /dev/null && echo "publish l1 ok"
sleep 2
ST=$(curl -s -o "$D/05-nested/req-nested-v2.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2n/deep")
echo "GET /e2e/blf2n/deep (L1 entry) -> HTTP $ST $(python3 -c "import json;d=json.load(open('$D/05-nested/req-nested-v2.json'));print('code=',d['code'],'route_id=',d.get('route_id'))")"
