#!/bin/bash
# D-04 variant a: child gets StripPrefix=1 (offline -> PATCH -> publish -> probe, expect 40401)
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
source "$D/ids.txt" 2>/dev/null || exit 1

"$A" POST "/v1/routes/$CID/offline" > "$D/01-d04/offline-child-a.json" && echo "offline-child: ok"
PT=$("$A" PATCH "/v1/routes/$CID" '{"filters":["StripPrefix=1"]}')
echo "$PT" > "$D/01-d04/patch-child-strip.json"
echo "patch-child-filters: $(printf '%s' "$PT" | python3 -c "import sys,json; d=json.load(sys.stdin); print('filters=',d.get('filters'),'code=',d.get('code'))" 2>/dev/null || echo RAW)"
"$A" POST "/v1/routes/$CID/publish" > "$D/01-d04/publish-child-a.json" && echo "publish-child: ok"
"$A" POST "/v1/routes/$DID/publish" > "$D/01-d04/publish-dispatch-a.json" && echo "publish-dispatch: ok"

sleep 2
ST=$(curl -s -o "$D/01-d04/req-a-body.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2/x")
echo "--- variant a (child StripPrefix=1) GET /e2e/blf2/x -> HTTP $ST"
python3 -m json.tool "$D/01-d04/req-a-body.json" 2>/dev/null || cat "$D/01-d04/req-a-body.json"
