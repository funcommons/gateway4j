#!/bin/bash
# D-04 setup: create child BACKEND (clean, variant-b state) + DISPATCH with PATH CONTAINS /e2e/blf2
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
mkdir -p "$D/01-d04"

CHILD=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_db","route_type":"BACKEND","path":"/e2e/blf2/**","upstream_url":"http://127.0.0.1:9391","sort_order":0,"remark":"BL-F2 D-04 child backend"}')
printf '%s\n' "$CHILD" > "$D/01-d04/create-child.json"
CID=$(printf '%s' "$CHILD" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")

DISP=$("$A" POST /v1/routes "{\"route_name\":\"e2e_blf2_d\",\"route_type\":\"DISPATCH\",\"path\":\"/e2e/blf2/**\",\"conditions\":[{\"condition_type\":\"PATH\",\"operator\":\"CONTAINS\",\"condition_key\":\"path\",\"condition_value\":\"/e2e/blf2\",\"target_route_id\":\"$CID\",\"priority\":0}],\"remark\":\"BL-F2 D-04 dispatch\"}")
printf '%s\n' "$DISP" > "$D/01-d04/create-dispatch.json"
DID=$(printf '%s' "$DISP" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")

printf 'CID=%s\nDID=%s\n' "$CID" "$DID" > "$D/ids.txt"
echo "created child=$CID dispatch=$DID"
