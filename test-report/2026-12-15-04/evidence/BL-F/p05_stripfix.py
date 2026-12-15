"""Probe 5: StripPrefix isolation experiment.
Replica: A(DISPATCH /e2e/blf/strip/** + StripPrefix=1) -condition-> B(BACKEND 9391 dead)
Control: C(DISPATCH /e2e/blf/nostrip/**, no filter) -condition-> D(BACKEND 9391 dead)
Expect: A-path request -> 40401 (branch eval on post-rewrite path); C-path -> 50200.
"""
import sys, json, time
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import create_route, publish, offline, delete_route, gw, save, log_len, log_lines_since, wait_config_loaded

R = "/tmp/gw4j-regress/BL-F/05-stripfix"
made = []
try:
    B = create_route({"route_name": "e2e_blf_strip_svc", "route_type": "BACKEND",
                      "upstream_url": "http://localhost:9391", "sort_order": 1})
    D = create_route({"route_name": "e2e_blf_nostrip_svc", "route_type": "BACKEND",
                      "upstream_url": "http://localhost:9391", "sort_order": 2})
    A = create_route({"route_name": "e2e_blf_strip", "route_type": "DISPATCH",
                      "path": "/e2e/blf/strip/**", "sort_order": 1,
                      "filters": ["StripPrefix=1"],
                      "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                      "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                      "target_route_id": str(B["id"]), "priority": 1}]})
    C = create_route({"route_name": "e2e_blf_nostrip", "route_type": "DISPATCH",
                      "path": "/e2e/blf/nostrip/**", "sort_order": 2,
                      "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                      "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                      "target_route_id": str(D["id"]), "priority": 1}]})
    made = [B["id"], D["id"], A["id"], C["id"]]
    print("created:", made)
    for rid in [B["id"], D["id"], A["id"], C["id"]]:
        publish(rid)
    mark = log_len()
    t0 = time.time()
    lat, line = wait_config_loaded(mark, timeout=50)
    print(f"reload after publish: latency_ms={lat} line={line}")
    time.sleep(0.3)

    results = {}
    for tag, path in (("strip", "/e2e/blf/strip/abc"), ("nostrip", "/e2e/blf/nostrip/abc")):
        st, hdrs, body = gw(path)
        try:
            b = json.loads(body)
            env = {k: b.get(k) for k in ("code", "message", "route_id", "trace_id")}
        except Exception:
            env = body[:200]
        results[tag] = {"status": st, "envelope": env, "trace_hdr": hdrs.get("X-Trace-Id")}
        print(tag, st, env)
    save(f"{R}/result.json", {"results": results})

    time.sleep(0.3)
    lines = log_lines_since(mark)
    keep = [l for l in lines if any(k in l for k in ("Dispatch", "Upstream unreachable", "Config loaded", "no path match"))]
    with open(f"{R}/log-excerpt.txt", "w") as f:
        f.write("\n".join(keep))
    print("log excerpt lines:", len(keep))
    for l in keep[:12]:
        print("  |", l[:160])
finally:
    for rid in made:
        try:
            offline(rid)
        except AssertionError as e:
            print("offline:", e)
    for rid in reversed(made):
        st = delete_route(rid)
        if st != 200:
            print("delete", rid, "->", st)
    print("cleaned", made)
