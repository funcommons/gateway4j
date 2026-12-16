#!/bin/bash
# D-08: POST /v1/routes with predicates+filters -> read back + DB check; then PATCH comparison
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
mkdir -p "$D/03-d08"

POST_R=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_p","route_type":"BACKEND","path":"/e2e/blf2p/**","upstream_url":"http://127.0.0.1:9391","sort_order":3,"predicates":["Method=GET,POST"],"filters":["StripPrefix=1"],"remark":"BL-F2 D-08 post retention"}')
printf '%s\n' "$POST_R" > "$D/03-d08/post-response.json"
PID8=$(printf '%s' "$POST_R" | python3 -c "import sys,json; print(json.load(sys.stdin).get('id') or '')")
echo "created id=$PID8"
printf '%s' "$POST_R" | python3 -c "import sys,json; d=json.load(sys.stdin); print('POST-response: predicates=',d.get('predicates'),'filters=',d.get('filters'),'status=',d.get('status'))"

GET_R=$("$A" GET "/v1/routes/$PID8")
printf '%s\n' "$GET_R" > "$D/03-d08/get-after-post.json"
printf '%s' "$GET_R" | python3 -c "import sys,json; d=json.load(sys.stdin); print('GET-after-POST: predicates=',d.get('predicates'),'filters=',d.get('filters'))"

PATCH_R=$("$A" PATCH "/v1/routes/$PID8" '{"filters":["StripPrefix=1","AddRequestHeader=X-Blf2, one"],"predicates":["Method=GET,POST"]}')
printf '%s\n' "$PATCH_R" > "$D/03-d08/patch-response.json"
printf '%s' "$PATCH_R" | python3 -c "import sys,json; d=json.load(sys.stdin); print('PATCH-response: predicates=',d.get('predicates'),'filters=',d.get('filters'),'code=',d.get('code'))"

printf 'PID8=%s\n' "$PID8" >> "$D/ids.txt"
