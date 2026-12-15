"""BL-F probe helper: admin API + gateway request + log polling."""
import json, subprocess, time, urllib.request, urllib.error

BASE = "http://localhost:9301"
GW = "http://localhost:9300"
LOG = "/tmp/gw4j-stack/gateway-9300.log"
TOKEN = open("/tmp/gw4j-regress/BL-F/token.txt").read().strip()

def api(method, path, body=None):
    req = urllib.request.Request(BASE + path, method=method)
    req.add_header("Authorization", "Bearer " + TOKEN)
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, data=data, timeout=15) as r:
            return r.status, json.loads(r.read().decode() or "null")
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw

def gw(path, host=None, method="GET"):
    req = urllib.request.Request(GW + path, method=method)
    if host:
        req.add_header("Host", host)
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, dict(r.headers), r.read().decode()[:800]
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read().decode()[:800]
    except Exception as e:
        return None, {}, "EXC:" + str(e)

def log_len():
    return int(subprocess.check_output(["wc", "-l", "<", LOG], shell=True).decode().strip() or 0) if False else sum(1 for _ in open(LOG))

def log_tail(n):
    out = subprocess.check_output(["tail", "-n", str(n), LOG]).decode()
    return out

def log_lines_since(start_len):
    lines = []
    with open(LOG) as f:
        for i, line in enumerate(f):
            if i >= start_len:
                lines.append(line.rstrip())
    return lines

def wait_config_loaded(start_len, timeout=50, expect_substr=None):
    """Poll gateway log for a new 'Config loaded' line after start_len. Returns (latency_ms, line) or (None, None)."""
    t0 = time.time()
    while time.time() - t0 < timeout:
        for line in log_lines_since(start_len):
            if "Config loaded" in line and (expect_substr is None or expect_substr in line):
                return int((time.time() - t0) * 1000), line
        time.sleep(0.05)
    return None, None

def create_route(payload):
    st, body = api("POST", "/v1/routes", payload)
    assert st == 200 and (body.get("id") if isinstance(body, dict) else None), f"create failed {st} {body}"
    return body

def publish(route_id):
    st, body = api("POST", f"/v1/routes/{route_id}/publish")
    assert st == 200, f"publish failed {st} {body}"
    return body

def offline(route_id):
    st, body = api("POST", f"/v1/routes/{route_id}/offline")
    assert st == 200, f"offline failed {st} {body}"
    return body

def delete_route(route_id):
    st, _ = api("DELETE", f"/v1/routes/{route_id}")
    return st

def save(path, obj):
    with open(path, "w") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)
    print("saved", path)
