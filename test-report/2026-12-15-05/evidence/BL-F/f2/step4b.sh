#!/bin/bash
# Hot-update latency v2: compare curl completion time with next "Config loaded" log timestamp.
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
LOG=/tmp/gw4j-stack/gateway-9300.log
source "$D/ids.txt"
FID=$(grep '^FID=' "$D/ids.txt" | cut -d= -f2)

snap() { grep -ac "Config loaded" "$LOG"; }
next_loaded_ts() { # $1 = baseline count; print epoch seconds of the line at index baseline+1 (1st new)
  python3 - "$LOG" "$1" <<'PYEOF'
import sys, re, time
from datetime import datetime
path, base = sys.argv[1], int(sys.argv[2])
pat = re.compile(r'^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})')
cnt = 0
with open(path, 'r', errors='replace') as f:
    for line in f:
        if 'Config loaded' in line:
            cnt += 1
            if cnt == base + 1:
                m = pat.match(line)
                dt = datetime.strptime(m.group(1), '%Y-%m-%d %H:%M:%S.%f')
                print(time.mktime(dt.timetuple()) + dt.microsecond/1e6)
                break
PYEOF
}

measure() { # $1=label $2=method path
  local label="$1" path="$2" base tend ts lat
  base=$(snap)
  tend=$(python3 -c "import time; print(time.time())")
  "$A" POST "$path" > /dev/null
  tend=$(python3 -c "import time; print(time.time())")
  cur="$base"
  for i in $(seq 1 120); do
    cur=$(snap)
    if [ "$cur" -gt "$base" ]; then break; fi
    sleep 0.25
  done
  ts=$(next_loaded_ts "$base")
  if [ -n "$ts" ] && [ "$ts" != "0" ]; then
    lat=$(python3 -c "print(round(($ts - $tend)*1000))")
    echo "$label: curl_done=$(python3 -c "print($tend)") first_ConfigLoaded=$ts latency=${lat}ms (lines +$((cur-base)))"
    echo "$label,$tend,$ts,$lat" >> "$D/04-hotupdate/latency-v2.csv"
  else
    echo "$label: NO new Config loaded within 30s (base=$base cur=${cur:-?})"
  fi
  sleep 1
}

{
echo "=== publish#A ==="; measure "publish-A" "/v1/routes/$FID/publish"
ST=$(curl -s -o "$D/04-hotupdate/req-pubA.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "probe after publish-A: HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-pubA.json'));print('code=',d['code'],'route_id=',d.get('route_id'))")"
echo "=== offline#A ==="; measure "offline-A" "/v1/routes/$FID/offline"
ST=$(curl -s -o "$D/04-hotupdate/req-offA.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "probe after offline-A: HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-offA.json'));print('code=',d['code'])")"
echo "=== publish#B ==="; measure "publish-B" "/v1/routes/$FID/publish"
ST=$(curl -s -o "$D/04-hotupdate/req-pubB.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "probe after publish-B: HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-pubB.json'));print('code=',d['code'],'route_id=',d.get('route_id'))")"
echo "=== offline#B ==="; measure "offline-B" "/v1/routes/$FID/offline"
ST=$(curl -s -o "$D/04-hotupdate/req-offB.json" -w "%{http_code}" "http://localhost:9300/e2e/blf2f/x")
echo "probe after offline-B: HTTP $ST $(python3 -c "import json;d=json.load(open('$D/04-hotupdate/req-offB.json'));print('code=',d['code'])")"
} 2>&1
echo "--- raw count sanity ---"
snap
