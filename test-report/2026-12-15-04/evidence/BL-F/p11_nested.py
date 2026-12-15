"""Probe 11: nested dispatch (L1 dispatch -> L2 dispatch -> BACKEND leaf), ADR-023 chain assembly."""
import sys, json, time
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import create_route, publish, offline, delete_route, api, gw, save, log_len, log_lines_since, wait_config_loaded

R = "/tmp/gw4j-regress/BL-F/11-nested"
made = []
def cleanup():
    for _ in range(2):
        for rid in reversed(made):
            try:
                offline(rid)
            except AssertionError:
                pass
            st = delete_route(rid)
            if st != 200:
                print("delete", rid, "->", st)
try:
    leaf = create_route({"route_name": "e2e_blf_leaf", "route_type": "BACKEND",
                         "upstream_url": "http://localhost:9391", "sort_order": 3})
    l2 = create_route({"route_name": "e2e_blf_l2", "route_type": "DISPATCH",
                       "path": "/e2e/blf/n2/**", "sort_order": 2,
                       "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                       "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                       "target_route_id": str(leaf["id"]), "priority": 1}]})
    l1 = create_route({"route_name": "e2e_blf_l1", "route_type": "DISPATCH",
                       "path": "/e2e/blf/n1/**", "sort_order": 1,
                       "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                       "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                       "target_route_id": str(l2["id"]), "priority": 1}]})
    made = [leaf["id"], l2["id"], l1["id"]]
    for rid in made:
        publish(rid)
    mark = log_len()
    lat, line = wait_config_loaded(mark, timeout=50)
    print("reload:", lat, "ms")
    time.sleep(0.2)

    st, hdrs, body = gw("/e2e/blf/n1/deep")
    print("nested hit:", st, body[:200])
    save(f"{R}/result.json", {"path": "/e2e/blf/n1/deep", "status": st,
         "trace_hdr": hdrs.get("X-Trace-Id"), "body": json.loads(body) if body.startswith("{") else body[:200],
         "route_ids": {"l1": l1["id"], "l2": l2["id"], "leaf": leaf["id"]}})

    time.sleep(0.3)
    keep = [l for l in log_lines_since(mark) if any(k in l for k in ("Dispatch", "Upstream unreachable"))]
    with open(f"{R}/log-excerpt.txt", "w") as f:
        f.write("\n".join(keep))
    for l in keep:
        print("  |", l[:200])

    # simulate preview for the same path (admin-side chain assembly cross-check)
    st2, sim = api("POST", "/v1/routes/simulate", {"path": "/e2e/blf/n1/deep", "method": "GET"})
    save(f"{R}/simulate.json", {"status": st2, "body": sim})
    print("simulate:", st2, json.dumps(sim)[:300] if isinstance(sim, dict) else sim)
finally:
    cleanup()
    print("cleaned", made)
