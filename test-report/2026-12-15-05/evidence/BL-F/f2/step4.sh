#!/bin/bash
# Experiment 4: hot update — create e2e_blf2_fwd (/e2e/blf2f/** -> 127.0.0.1:9391 dead),
# publish x3 with latency measurement (POST -> first "Config loaded" line), probe 50200,
# offline with latency, probe 40400.
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
LOG=/tmp/gw4j-stack/gateway-9300.log
mkdir -p "$D/04-hotupdate"

FWD=$("$A" POST /v1/routes '{"route_name":"e2e_blf2_fwd","route_type":"BACKEND","path":"/e2e/blf2f/**","upstream_url":"http://127.0.0.1:9391","sort_order":4,"remark":"BL-F2 hot update"}')
printf '%s\n' "$FWD" > "$D/04-hotupdate/create-fwd.json"
FID=$(printf '%s' "$FWD" | python3 -c "import sys,json; print(json.load(sys.stdin)['id'])")
printf 'FID=%s\n' "$FID" >> "$D/ids.txt"
echo "fwd id=$FID"

for i in 1 2 3; do
  # offline+publish cycle for i>1 to get 3 independent publish events
  if [ "$i" -gt 1 ]; then
    "$A" POST "/v1/routes/$FID/offline" > /dev/null
    sleep 1
  fi
  T0=$(python3 -c "import time; print(time.time())")
  "$A" POST "/v1/routes/$FID/publish" > /dev/null
  # wait until TWO new "Config loaded" lines appear (config-push-1/2 each reload once) or timeout 10s
  BASE=$(grep -ac "Config loaded" "$LOG")
  for t in $(seq 1 100); do
    CUR=$(grep -ac "Config loaded" "$LOG")
    NEW=$((CUR - BASE))
    if [ "$NEW" -ge 2 ]; then break; fi
    sleep 0.1
  done
  CUR=$(grep -ac "Config loaded" "$LOG")
  T1=$(python3 -c "import time; print(time.time())")
  LAT=$(python3 -c "print(round(($T1-$T0)*1000))")
  echo "publish#$i: post->2xConfigLoaded latency=$LAT ms (new lines=$((CUR-BASE)))"
  echo "publish#$i T0=$(python3 -c "print($T0)") T1=$(python3 -c "print($T1)") newlines=$((CUR-BASE))" >> "$D/04-hotupdate/publish-latency.txt"
  sleep 1
done

echo "--- probe after publish ---"
ST=$(curl -s -o "$D/04-hotupdate/req-after-publish.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "GET /e2e/blf2f/x -> HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-after-publish.json'));print('code=',d['code'],'route_id=',d.get('route_id'))")"

echo "--- offline with latency ---"
BASE=$(grep -ac "Config loaded" "$LOG")
T0=$(python3 -c "import time; print(time.time())")
"$A" POST "/v1/routes/$FID/offline" > /dev/null
for t in $(seq 1 100); do
  CUR=$(grep -ac "Config loaded" "$LOG")
  NEW=$((CUR - BASE))
  if [ "$NEW" -ge 2 ]; then break; fi
  sleep 0.1
done
T1=$(python3 -c "import time; print(time.time())")
LAT=$(python3 -c "print(round(($T1-$T0)*1000))")
echo "offline: post->2xConfigLoaded latency=$LAT ms"
echo "offline T0=$(python3 -c "print($T0)") T1=$(python3 -c "print($T1)")" >> "$D/04-hotupdate/publish-latency.txt"
sleep 1
ST=$(curl -s -o "$D/04-hotupdate/req-after-offline.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "GET /e2e/blf2f/x after offline -> HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-after-offline.json'));print('code=',d['code'],'route_id=',d.get('route_id'))")"
