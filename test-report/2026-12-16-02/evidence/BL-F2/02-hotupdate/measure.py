import sys, time, re, datetime, json, subprocess
label, method, url = sys.argv[1], sys.argv[2], sys.argv[3]
bodyf = sys.argv[4] if len(sys.argv) > 4 else None
tok = open('/tmp/gw4j-regress4/BL-F2/token.txt').read().strip()
LOG = '/tmp/gw4j-stack/gateway-9300.log'
def cnt(): return sum(1 for l in open(LOG, errors='replace') if 'Config loaded' in l)
before = cnt()
t0 = time.time()
cmd = ['curl','-s','-m','20','-X',method,url,'-H',f'Authorization: Bearer {tok}','-o',f'{label}.json','-w','%{http_code} %{time_total}']
if bodyf: cmd += ['-H','Content-Type: application/json','-d','@'+bodyf]
r = subprocess.run(cmd, capture_output=True, text=True)
httpc, tt = r.stdout.split()
tresp = t0 + float(tt)
time.sleep(1.0)
lines = [l for l in open(LOG, errors='replace') if 'Config loaded' in l]
if len(lines) != before + 1:
    print(f'{label} ANOMALY no-new-line before={before} after={len(lines)}')
else:
    m = re.match(r'(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})', lines[before])
    ts = datetime.datetime.strptime(m.group(1), '%Y-%m-%d %H:%M:%S.%f').timestamp()
    delta = (ts - tresp) * 1000
    body = json.load(open(f'{label}.json'))
    d = body.get('data')
    st = d.get('status') if isinstance(d, dict) else None
    rm = re.search(r'routes=\d+ \(published=\d+\)', lines[before])
    print(f'{label} http={httpc} time_total={tt} delta_ms={delta:+.1f} env_code={body.get("code")} status={st} {rm.group(0) if rm else ""}')
