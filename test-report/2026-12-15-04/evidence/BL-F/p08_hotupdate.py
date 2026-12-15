"""Probes 8-10: hot-update push latency (3 publish samples) + new route hit 502 + offline removal 404."""
import sys, json, time
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import create_route, publish, offline, delete_route, gw, save, log_len, wait_config_loaded

R = "/tmp/gw4j-regress/BL-F"
fwd = create_route({"route_name": "e2e_blf_fwd", "route_type": "BACKEND",
                    "path": "/e2e/blf/fwd/**", "upstream_url": "http://localhost:9391",
                    "sort_order": 5})
rid = fwd["id"]
print("created e2e_blf_fwd id=", rid)
samples = []
try:
    for i in range(3):
        if i:
            offline(rid)
            mark = log_len()
            t0 = time.time()
            lat_off, _ = wait_config_loaded(mark, timeout=50)
            print(f"  cycle{i}: offline->reload {lat_off}ms")
        publish(rid)
        mark = log_len()
        t0 = time.time()
        lat, line = wait_config_loaded(mark, timeout=50)
        ms = (time.time() - t0) * 1000 if lat is None else lat
        samples.append({"cycle": i, "publish_to_config_loaded_ms": lat, "log_line": line})
        print(f"  cycle{i}: publish->Config loaded {lat}ms")
    save(f"{R}/08-push-latency/samples.json", {"route_id": rid, "samples": samples})
    lats = [s["publish_to_config_loaded_ms"] for s in samples if s["publish_to_config_loaded_ms"] is not None]
    print("publish latency samples:", lats, "mean=", round(sum(lats)/len(lats), 1) if lats else None)

    time.sleep(0.2)
    st, hdrs, body = gw("/e2e/blf/fwd/probe")
    save(f"{R}/09-new-route-hit.json", {"path": "/e2e/blf/fwd/probe", "status": st,
         "trace_hdr": hdrs.get("X-Trace-Id"), "body": body[:400]})
    print("new route hit:", st, body[:160])

    offline(rid)
    mark = log_len()
    lat, line = wait_config_loaded(mark, timeout=50)
    print("offline->reload:", lat, "ms")
    time.sleep(0.2)
    st, hdrs, body = gw("/e2e/blf/fwd/probe")
    save(f"{R}/10-offline-removed.json", {"path": "/e2e/blf/fwd/probe", "status": st,
         "trace_hdr": hdrs.get("X-Trace-Id"), "body": body[:400], "offline_to_reload_ms": lat})
    print("after offline:", st, body[:160])
finally:
    st = delete_route(rid)
    print("deleted", rid, "->", st)
