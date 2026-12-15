"""Probe 6: host semantics — which SCG route wins per Host header."""
import sys, json
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import gw, save

CASES = [
    ("nohost", None, "/api/order/list"),
    ("api.example.com", "api.example.com", "/api/order/list"),
    ("evil.com", "evil.com", "/api/order/list"),
    ("demo.example.com", "foo.demo.example.com", "/demo/x"),
    ("nohost-demo", None, "/demo/x"),
    ("evil-static", "evil.com", "/static/app.css"),
    ("api-static", "api.example.com", "/static/app.css"),
    ("api-user", "api.example.com", "/api/user/list"),
]
out = {}
for tag, host, path in CASES:
    st, hdrs, body = gw(path, host=host)
    try:
        b = json.loads(body)
        env = {k: b.get(k) for k in ("code", "message", "route_id", "trace_id")}
    except Exception:
        env = body[:120]
    out[tag] = {"host": host, "path": path, "status": st, "envelope": env}
    print(f"{tag:18s} host={str(host):16s} {path:18s} -> {st} {env}")
save("/tmp/gw4j-regress/BL-F/06-host/host-matrix.json", out)
