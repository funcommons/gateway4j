#!/bin/bash
# $1=action(publish|offline) $2=label $3=route_id
TOKEN=$(cat /tmp/gw4j-regress3/BL-F2/token.txt)
DIR=/tmp/gw4j-regress3/BL-F2/03-hotupdate
BASE=$(grep -c "Config loaded" /tmp/gw4j-stack/gateway-9300.log)
T0=$(python3 -c 'import time; print(time.time_ns())')
RES=$(curl -s -X POST "http://127.0.0.1:9301/v1/routes/$3/$1" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"change_description":"R3-BLF2 热更新时延样本 '"$2"'"}' -o "$DIR/req-$2.json" -w "%{http_code} %{time_total}")
T1=$(python3 -c 'import time; print(time.time_ns())')
sleep 0.3
AFTER=$(grep -c "Config loaded" /tmp/gw4j-stack/gateway-9300.log)
LINE=$(grep "Config loaded" /tmp/gw4j-stack/gateway-9300.log | tail -1)
python3 - "$T0" "$T1" "$BASE" "$AFTER" "$LINE" "$RES" "$2" <<'PY'
import sys, json, re
from datetime import datetime
t0, t1, base, after, line, res, label = sys.argv[1:8]
t0, t1 = int(t0)/1e9, int(t1)/1e9
code, tt = res.split()
resp_ts = t0 + float(tt)  # curl completion timestamp (approx)
# newest Config loaded timestamp
m = re.match(r'(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})', line)
cl_ts = datetime.strptime(m.group(1), '%Y-%m-%d %H:%M:%S.%f').timestamp()
delta_ms = (cl_ts - resp_ts) * 1000
d = json.load(open(f'/tmp/gw4j-regress3/BL-F2/03-hotupdate/req-{label}.json'))
data = d.get('data') or d
print(f'{label}: http={code} t_total_ms={float(tt)*1000:.1f} lines {base}->{after} cl_ts={m.group(1)} delta_ms={delta_ms:+.1f} status={data.get("status")} ver={data.get("config_version")}')
PY
