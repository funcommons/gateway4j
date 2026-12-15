"""Probe 2-4: envelope integrity 50200/40400/40401 (+50202 bonus) with header/body trace cross-check."""
import sys, json
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import gw, save

CASES = [
    ("02-envelope-50200", "/api/order/list", None, 502, 50200),
    ("03-envelope-40400", "/e2e/__none__", None, 404, 40400),
    ("04-envelope-40401", "/api/user/list", None, 404, 40401),
    ("04b-envelope-50202", "/api/pay/charge", "api.example.com", 502, 50202),
]
for name, path, host, exp_status, exp_code in CASES:
    st, hdrs, body = gw(path, host=host)
    trace_hdr = hdrs.get("X-Trace-Id") or hdrs.get("x-trace-id")
    try:
        b = json.loads(body)
        trace_body = b.get("trace_id")
        check = {
            "status_matches": st == exp_status,
            "code_matches": b.get("code") == exp_code,
            "trace_header_present": bool(trace_hdr),
            "trace_header_eq_body": trace_hdr == trace_body,
            "success_false": b.get("success") is False,
            "fail_true": b.get("fail") is True,
            "route_id": b.get("route_id"),
            "target_route": b.get("target_route"),
        }
    except Exception as e:
        trace_body = None
        check = {"parse_error": str(e)}
    rec = {"path": path, "host": host, "http_status": st, "x_trace_id_header": trace_hdr,
           "body": b if trace_body else body[:300], "checks": check}
    save(f"/tmp/gw4j-regress/BL-F/{name}.json", rec)
    print(name, st, check)
