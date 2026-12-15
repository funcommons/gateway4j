"""Probe 5 v3: StripPrefix isolation — filters applied via PATCH (POST drops them)."""
import sys, json, time
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import create_route, publish, offline, delete_route, api, gw, save, log_len, log_lines_since, wait_config_loaded

R = "/tmp/gw4j-regress/BL-F/05-stripfix"
made = []
def cleanup():
    for rid in reversed(made):
        try:
            offline(rid)
        except AssertionError as e:
            print("offline:", e)
    for _ in range(2):
        for rid in reversed(made):
            st = delete_route(rid)
            if st != 200:
                print("delete", rid, "->", st)
try:
    B = create_route({"route_name": "e2e_blf_strip_svc", "route_type": "BACKEND",
                      "upstream_url": "http://localhost:9391", "sort_order": 1})
    D = create_route({"route_name": "e2e_blf_nostrip_svc", "route_type": "BACKEND",
                      "upstream_url": "http://localhost:9391", "sort_order": 2})
    A = create_route({"route_name": "e2e_blf_strip", "route_type": "DISPATCH",
                      "path": "/e2e/blf/strip/**", "sort_order": 1,
                      "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                      "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                      "target_route_id": str(B["id"]), "priority": 1}]})
    C = create_route({"route_name": "e2e_blf_nostrip", "route_type": "DISPATCH",
                      "path": "/e2e/blf/nostrip/**", "sort_order": 2,
                      "conditions": [{"condition_type": "PATH", "operator": "CONTAINS",
                                      "condition_key": "/e2e/blf", "condition_value": "/e2e/blf",
                                      "target_route_id": str(D["id"]), "priority": 1}]})
    made = [B["id"], D["id"], A["id"], C["id"]]
    # POST /v1/routes silently drops filters -> apply via PATCH (S13-B1)
    st, patched = api("PATCH", f"/v1/routes/{A['id']}", {"filters": ["StripPrefix=1"]})
    print("PATCH A filters:", st, patched.get("filters") if isinstance(patched, dict) else patched)
    assert st == 200 and patched.get("filters") == ["StripPrefix=1"], "PATCH filters failed"
    for rid in made:
        publish(rid)
    mark = log_len()
    lat, line = wait_config_loaded(mark, timeout=50)
    print(f"reload: {lat}ms")
    time.sleep(0.3)

    results = {}
    for tag, path in (("strip", "/e2e/blf/strip/abc"), ("nostrip", "/e2e/blf/nostrip/abc")):
        st2, hdrs, body = gw(path)
        try:
            b = json.loads(body)
            env = {k: b.get(k) for k in ("code", "message", "route_id", "trace_id")}
        except Exception:
            env = body[:200]
        results[tag] = {"status": st2, "envelope": env, "trace_hdr": hdrs.get("X-Trace-Id")}
        print(tag, st2, env)
    save(f"{R}/run2-with-patch-filter/result.json", {"results": results,
         "patch_evidence": {"route_id": A["id"], "filters_after_patch": patched.get("filters")}})

    time.sleep(0.3)
    keep = [l for l in log_lines_since(mark) if any(k in l for k in ("Dispatch", "Upstream unreachable", "Config loaded", "no path match"))]
    with open(f"{R}/run2-with-patch-filter/log-excerpt.txt", "w") as f:
        f.write("\n".join(keep))
    for l in keep:
        print("  |", l[:200])
finally:
    cleanup()
    print("cleaned", made)
