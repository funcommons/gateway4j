"""Probe 7: plugin chain execution evidence + live echo + metrics write-side."""
import sys, json, time, threading, http.server, socketserver
sys.path.insert(0, "/tmp/gw4j-regress/BL-F")
from gwlib import create_route, publish, offline, delete_route, gw, save, log_len, log_lines_since, wait_config_loaded

R = "/tmp/gw4j-regress/BL-F/07-chain"
made = []

class Echo(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps({"echo": True, "tag": "blf-echo-9399", "path": self.path,
                           "host": self.headers.get("Host")}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *a):
        pass

srv = socketserver.TCPServer(("127.0.0.1", 9399), Echo)
threading.Thread(target=srv.serve_forever, daemon=True).start()
print("echo on 9399")

try:
    live = create_route({"route_name": "e2e_blf_live", "route_type": "BACKEND",
                         "path": "/e2e/blf/live/**", "upstream_url": "http://127.0.0.1:9399",
                         "sort_order": 5})
    made = [live["id"]]
    publish(live["id"])
    mark = log_len()
    lat, line = wait_config_loaded(mark, timeout=50)
    print("reload:", lat, "ms")
    time.sleep(0.2)

    out = {}
    for tag, host in (("nohost", None), ("apihost", "api.example.com")):
        st, hdrs, body = gw("/e2e/blf/live/ping", host=host)
        out[tag] = {"status": st, "body": body[:300], "trace_hdr": hdrs.get("X-Trace-Id")}
        print(tag, st, body[:160])
    save(f"{R}/live-route-result.json", out)

    time.sleep(0.4)
    keep = [l for l in log_lines_since(mark) if any(k in l for k in
            ("LoggingPlugin", "TracingPlugin", "MetricsPlugin", "TraceId", "tracing", "metrics"))]
    with open(f"{R}/chain-log-excerpt.txt", "w") as f:
        f.write("\n".join(keep[:40]))
    print("--- chain log lines (first 14) ---")
    for l in keep[:14]:
        print("  |", l[:220])

    # metrics write-side: redis hash field shape
    import subprocess
    h = subprocess.run(["docker", "exec", "redis", "redis-cli", "hgetall", "gateway4j:metrics:routes"],
                       capture_output=True, text=True).stdout
    with open(f"{R}/redis-metrics-routes.txt", "w") as f:
        f.write(h)
    lines = h.strip().splitlines()
    print("--- redis metrics fields (first 12) ---")
    for i in range(0, min(len(lines), 24), 2):
        print("  ", lines[i], "=", lines[i+1][:80] if i+1 < len(lines) else "")
finally:
    for rid in reversed(made):
        offline(rid)
        delete_route(rid)
    srv.shutdown()
    print("cleaned", made)
