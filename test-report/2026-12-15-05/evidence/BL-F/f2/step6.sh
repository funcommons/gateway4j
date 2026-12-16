#!/bin/bash
# Cleanup: offline (if needed) then delete all e2e_blf2_* routes; verify counts.
set -uo pipefail
D=/tmp/gw4j-regress2/BL-F2
A="$D/api.sh"
mkdir -p "$D/cleanup"

NAMES="e2e_blf2_d e2e_blf2_db e2e_blf2_h e2e_blf2_hb e2e_blf2_s e2e_blf2_p e2e_blf2_fwd e2e_blf2_l1 e2e_blf2_l2 e2e_blf2_lb"
: > "$D/cleanup/cleanup.log"
for n in $NAMES; do
  DET=$("$A" GET "/v1/routes?keyword=$n")
  ID=$(printf '%s' "$DET" | python3 -c "
import sys, json
d = json.load(sys.stdin)
def walk(nodes):
    for r in nodes:
        if r.get('route_name') == '$n':
            return r['id']
        c = walk(r.get('children') or [])
        if c: return c
    return None
print(walk(d) or '')")
  if [ -z "$ID" ]; then echo "$n: NOT FOUND (already gone)" | tee -a "$D/cleanup/cleanup.log"; continue; fi
  ST=$(printf '%s' "$DET" | python3 -c "
import sys, json
d = json.load(sys.stdin)
def walk(nodes):
    for r in nodes:
        if r.get('route_name') == '$n':
            return r['status']
        c = walk(r.get('children') or [])
        if c: return c
    return None
print(walk(d))")
  if [ "$ST" = "PUBLISHED" ]; then
    "$A" POST "/v1/routes/$ID/offline" >> "$D/cleanup/cleanup.log" && echo "$n ($ID): offline ok" | tee -a "$D/cleanup/cleanup.log"
  fi
  DEL=$("$A" DELETE "/v1/routes/$ID")
  echo "$n ($ID, $ST): delete $(printf '%s' "$DEL" | head -c 120)" | tee -a "$D/cleanup/cleanup.log"
done
