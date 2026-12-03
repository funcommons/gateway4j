#!/usr/bin/env python3
# =============================================================================
# bench-upstream.py — 压测/soak 用的极简回显上游（标准库，无第三方依赖）
#
# 用途  : 给 scripts/bench/bench.sh 与 scripts/soak.sh 当真实后端——网关路由指到
#         本服务，让 wrk 流量真正走到 200，而不是落在 502 错误语义上。
# 行为  : 任何方法/任何路径 → HTTP 200，body 为回显 JSON（路径、查询串、请求头
#         按需回显）；不落盘、不限并发（ThreadingHTTPServer）。
# 用法  :   python3 deploy/bench-upstream.py                 # 监听 127.0.0.1:18093
#           BIND=0.0.0.0 PORT=18093 python3 deploy/bench-upstream.py
#         环境变量：PORT（缺省 18093）、BIND（缺省 127.0.0.1；Linux 上网关跑在
#         docker 里时用 BIND=0.0.0.0，路由 upstream_url 填 host.docker.internal:18093）
# 退出码 : 0 = 正常退出（SIGINT/SIGTERM）；1 = 端口被占用等启动失败。
# =============================================================================

import json
import os
import signal
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("PORT", "18093"))
BIND = os.environ.get("BIND", "127.0.0.1")


class EchoHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"   # keep-alive：wrk 高并发下避免每次重建连接
    server_version = "gw4j-bench-upstream/1.0"

    def do_GET(self):
        self._echo()

    def do_POST(self):
        self._echo()

    def do_PUT(self):
        self._echo()

    def do_DELETE(self):
        self._echo()

    def do_HEAD(self):
        self._echo(head_only=True)

    def _echo(self, head_only=False):
        length = int(self.headers.get("Content-Length") or 0)
        body_bytes = self.rfile.read(length) if length > 0 else b""
        payload = json.dumps({
            "upstream": "bench-upstream",
            "method": self.command,
            "path": self.path,
            "body_len": length,
            "has_body": length > 0,
            "trace_id": self.headers.get("X-Trace-Id"),
        }).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        if not head_only:
            self.wfile.write(payload)

    def log_message(self, fmt, *args):
        # 压测场景日志会淹没终端：只在 stderr 打一行轻量计数口径的静默处理。
        pass


def main():
    try:
        server = ThreadingHTTPServer((BIND, PORT), EchoHandler)
    except OSError as e:
        print(f"bench-upstream: listen {BIND}:{PORT} failed: {e}", file=sys.stderr)
        return 1
    server.daemon_threads = True

    def shutdown(signum, _frame):
        # 优雅关停：不再 accept，结束在途请求后退出（退出码 0）
        server.shutdown()

    signal.signal(signal.SIGTERM, shutdown)
    signal.signal(signal.SIGINT, shutdown)
    print(f"bench-upstream listening on {BIND}:{PORT}", flush=True)
    try:
        server.serve_forever(poll_interval=0.2)
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
