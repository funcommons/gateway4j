#!/bin/bash
# Experiment 5: nested two-level dispatch e2e_blf2_l1 (DISPATCH) -> e2e_blf2_l2 (DISPATCH) -> e2e_blf2_lb (BACKEND)
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
mkdir -p "$D/05-nested"

LB=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_lb","route_type":"BACKEND","path":"/e2e/blf2n/**","upstream_url":"http://127.0.0.1:9391","sort_order":5,"remark":"BL-F2 nested leaf"}')
LBID=$(printf '%s' "$LB" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "lb=$LBID"

L2=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_l2","route_type":"DISPATCH","path":"/e2e/blf2n/**","sort_order":5,"conditions":[{"condition_type":"PATH","operator":"CONTAINS","condition_key":"path","condition_value":"/e2e/blf2n","target_route_id":"'"$LBID"'","priority":0}],"remark":"BL-F2 nested level2"}')
L2ID=$(printf '%s' "$L2" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "l2=$L2ID"

PB=$("$A" PATCH "/v1/routes/$LBID" '{"parent_route_id":"'"$L2ID"'"}')
echo "lb parent: $(printf '%s' "$PB" | python3 -c "import sys,json; print(json.load(sys.stdin).get('parent_route_id'))" 2>/dev/null)"

L1=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_l1","route_type":"DISPATCH","path":"/e2e/blf2n/**","sort_order":6,"conditions":[{"condition_type":"PATH","operator":"CONTAINS","condition_key":"path","condition_value":"/e2e/blf2n","target_route_id":"'"$L2ID"'","priority":0}],"remark":"BL-F2 nested level1"}')
L1ID=$(printf '%s' "$L1" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
echo "l1=$L1ID"
PB2=$("$A" PATCH "/v1/routes/$L2ID" '{"parent_route_id":"'"$L1ID"'"}')
echo "l2 parent: $(printf '%s' "$PB2" | python3 -c "import sys,json; print(json.load(sys.stdin).get('parent_route_id'))" 2>/dev/null)"

printf 'LBID=%s\nL2ID=%s\nL1ID=%s\n' "$LBID" "$L2ID" "$L1ID" >> "$D/ids.txt"
for id in "$LBID" "$L2ID" "$L1ID"; do
  "$A" POST "/v1/routes/$id/publish" > /dev/null && echo "publish $id: ok"
done
sleep 2
ST=$(curl -s -o "$D/05-nested/req-nested.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2n/deep")
echo "GET /e2e/blf2n/deep -> HTTP $ST $(python3 -c "import json;d=json.load(open('$D/05-nested/req-nested.json'));print('code=',d['code'],'route_id=',d.get('route_id'),'trace_id=',d.get('trace_id'))")"
