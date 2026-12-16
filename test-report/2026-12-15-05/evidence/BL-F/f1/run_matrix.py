#!/usr/bin/env python3
import json, subprocess, time, re, os
BASE = "/tmp/gw4j-regress2/BL-F1"
MATRIX_DIR = os.path.join(BASE, "01-matrix")
os.makedirs(MATRIX_DIR, exist_ok=True)
HOSTS = [("default-localhost", None), ("api.example.com", "api.example.com"),
         ("wild.demo.example.com", "wild.demo.example.com"), ("evil.com", "evil.com")]
PATHS = ["/api/user/list", "/api/order/list", "/api/product/list", "/api/pay/submit",
         "/static/app.css", "/demo/anything", "/e2e/__none__"]
rows = []
for hname, hval in HOSTS:
    for p in PATHS:
        cmd = ["curl", "-s", "-i", "--max-time", "10", "-w", "\n__META__%{http_code}|%{time_total}"]
        if hval:
            cmd += ["-H", "Host: " + hval]
        cmd.append("http://localhost:9300" + p)
        t0 = time.time()
        out = subprocess.run(cmd, capture_output=True, text=True).stdout
        dt = round((time.time() - t0) * 1000)
        m = re.search(r"__META__(\d+)\|([\d.]+)$", out)
        http_code = m.group(1) if m else "?"
        curl_ms = round(float(m.group(2)) * 1000) if m else -1
        raw = out[:m.start()] if m else out
        head, _, body = raw.partition("\r\n\r\n")
        if not body and "\n\n" in raw:
            head, _, body = raw.partition("\n\n")
        status_line = head.splitlines()[0] if head else "?"
        trace_hdr = ""
        for line in head.splitlines():
            if line.lower().startswith("x-trace-id:"):
                trace_hdr = line.split(":", 1)[1].strip()
        bj = {}
        try:
            bj = json.loads(body)
        except Exception:
            pass
        fname = hname + "__" + re.sub(r"[^a-zA-Z0-9]", "_", p) + ".txt"
        with open(os.path.join(MATRIX_DIR, fname), "w") as f:
            f.write(raw)
        rows.append({"host": hname, "path": p, "http_status": int(http_code) if http_code.isdigit() else http_code,
                     "scg_line": status_line, "curl_ms": curl_ms, "client_total_ms": dt,
                     "x_trace_id_header": trace_hdr, "body_code": bj.get("code"), "body_message": bj.get("message"),
                     "body_route_id": bj.get("route_id"), "body_trace_id": bj.get("trace_id"),
                     "body_success": bj.get("success"), "body_fail": bj.get("fail"),
                     "body_raw": body[:300], "file": fname})
        print(f"{hname:24s} {p:20s} -> {http_code} code={bj.get('code')} route={bj.get('route_id')} {dt}ms")
with open(os.path.join(BASE, "01-matrix.json"), "w") as f:
    json.dump(rows, f, ensure_ascii=False, indent=1)
print("TOTAL", len(rows), "requests")
