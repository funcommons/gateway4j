#!/bin/bash
# D-04 seed recheck + variant c: StripPrefix on DISPATCH layer
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
source "$D/ids.txt" 2>/dev/null || exit 1
mkdir -p "$D/01-d04"

probe() { # label path host
  local label="$1" path="$2" host="${3:-}"
  local st body
  if [ -n "$host" ]; then
    st=$(curl -s -o "/tmp/gw4j-regress2/BL-F2/01-d04/seed-$label.json" -w "%{http_code}" -H "Host: $host" "http://localhost:9300$path")
  else
    st=$(curl -s -o "/tmp/gw4j-regress2/BL-F2/01-d04/seed-$label.json" -w "%{http_code}" "http://localhost:9300$path")
  fi
  echo "seed[$label] $path host=${host:-default} -> HTTP $st $(python3 -c "import json;d=json.load(open('/tmp/gw4j-regress2/BL-F2/01-d04/seed-$label.json'));print('code=',d['code'],'route_id=',d.get('route_id'))" 2>/dev/null)"
}

probe user-default /api/user/list
probe user-apihost /api/user/list api.example.com
probe demo-demohost /demo/x demo.example.com
probe order-default /api/order/list

# variant c: strip on DISPATCH layer (child already has StripPrefix from variant a; keep it —
# independent evidence wanted on clean child, so first remove child strip again)
"$A" POST "/v1/routes/$CID/offline" > /dev/null && echo "offline-child: ok"
PT=$("$A" PATCH "/v1/routes/$CID" '{"filters":[]}'); echo "patch-child-clean: $(printf '%s' "$PT" | python3 -c "import sys,json; print(json.load(sys.stdin).get('filters'))" 2>/dev/null)"
"$A" POST "/v1/routes/$CID/publish" > /dev/null && echo "publish-child: ok"
"$A" POST "/v1/routes/$DID/offline" > /dev/null && echo "offline-dispatch: ok"
PTD=$("$A" PATCH "/v1/routes/$DID" '{"filters":["StripPrefix=1"]}')
echo "patch-dispatch-strip: $(printf '%s' "$PTD" | python3 -c "import sys,json; print(json.load(sys.stdin).get('filters'))" 2>/dev/null)"
"$A" POST "/v1/routes/$DID/publish" > /dev/null && echo "publish-dispatch: ok"
sleep 2
ST=$(curl -s -o "$D/01-d04/req-c-body.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2/x")
echo "--- variant c (DISPATCH StripPrefix=1, child clean) GET /e2e/blf2/x -> HTTP $ST"
python3 -m json.tool "$D/01-d04/req-c-body.json" 2>/dev/null || cat "$D/01-d04/req-c-body.json"
