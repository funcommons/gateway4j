#!/bin/bash
# D-05 setup: host layer pair + independent backend, publish, probes
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
source "$D/ids.txt" 2>/dev/null || exit 1
mkdir -p "$D/02-d05"

HB=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_hb","route_type":"BACKEND","path":"/e2e/blf2h/**","upstream_url":"http://127.0.0.1:9391","parent_route_id":"'"$DID_H"'","sort_order":1,"remark":"BL-F2 D-05 host child"}' 2>/dev/null)
# DID_H not known yet — create dispatch first instead
# order of ops: create hb first w/o parent, create host dispatch with condition, then PATCH hb parent_route_id
HB=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_hb","route_type":"BACKEND","path":"/e2e/blf2h/**","upstream_url":"http://127.0.0.1:9391","sort_order":1,"remark":"BL-F2 D-05 host child"}')
printf '%s\n' "$HB" > "$D/02-d05/create-hb.json"
HBID=$(printf '%s' "$HB" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "hb=$HBID"

HD=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_h","route_type":"DISPATCH","host":"h1.test","path":"/**","sort_order":0,"conditions":[{"condition_type":"PATH","operator":"CONTAINS","condition_key":"path","condition_value":"/e2e/blf2h","target_route_id":"'"$HBID"'","priority":0}],"remark":"BL-F2 D-05 host layer"}')
printf '%s\n' "$HD" > "$D/02-d05/create-hd.json"
HDID=$(printf '%s' "$HD" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "hd=$HDID"

PB=$("$A" PATCH "/v1/routes/$HBID" '{"parent_route_id":"'"$HDID"'"}')
printf '%s\n' "$PB" > "$D/02-d05/patch-hb-parent.json"
echo "hb parent patched: $(printf '%s' "$PB" | python3 -c "import sys,json; print(json.load(sys.stdin).get('parent_route_id'))" 2>/dev/null)"

SB=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_s","route_type":"BACKEND","path":"/e2e/blf2-s/**","upstream_url":"http://127.0.0.1:9391","sort_order":2,"remark":"BL-F2 D-05 independent backend"}')
printf '%s\n' "$SB" > "$D/02-d05/create-sb.json"
SBID=$(printf '%s' "$SB" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "sb=$SBID"

printf 'HBID=%s\nHDID=%s\nSBID=%s\n' "$HBID" "$HDID" "$SBID" >> "$D/ids.txt"
for id in "$HBID" "$HDID" "$SBID"; do
  "$A" POST "/v1/routes/$id/publish" > /dev/null && echo "publish $id: ok"
done
sleep 2

probe() { # label path host
  local label="$1" path="$2" host="$3"
  local st
  st=$(curl -s -o "$D/02-d05/probe-$label.json" -w "%{http_code}" -H "Host: $host" "http://localhost:9300$path")
  echo "probe[$label] $path Host=$host -> HTTP $st $(python3 -c "import json;d=json.load(open('$D/02-d05/probe-$label.json'));print('code=',d['code'],'route_id=',d.get('route_id'))" 2>/dev/null)"
}
probe a-hmask-host /e2e/blf2-s/x h1.test
probe a2-indep-nohost /e2e/blf2-s/x other.test
probe b2-hostchain /e2e/blf2h/x h1.test
probe b-child-notinherit /e2e/blf2h/x other.test
