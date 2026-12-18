-- =============================================================================
-- plugins.lua — wrk 场景 2：全局插件链全开
--
-- 用途  : 打 bench_plugins 路由（全局插件链处于启用态：种子仅 metrics 一个全局
--         插件在跑——S23 单链化已合并成对 -post 行、不存在 metrics-post；
--         bench.sh --full 时再加 security/cache/rate-limiter/sharing/logging/
--         tracing 全家桶），测插件链开销对比 direct。
-- 用法  : 由 bench.sh 调用（也可手工）：
--           wrk -t2 -c200 -d60s --latency -s scripts/bench/plugins.lua \
--               http://127.0.0.1:9300/bench-plugins/echo
-- 输出  : __WRK_JSON__ {...} 一行（同 direct.lua 口径）。
-- =============================================================================

wrk.path = "/bench-plugins/echo"
wrk.method = "GET"
wrk.body = nil
wrk.headers["Accept"] = "application/json"
-- 带 trace 头：覆盖「插件链读/写 exchange attribute + tracing 类插件」的真实形态
wrk.headers["X-Trace-Id"] = "bench-plugins"

function done(summary, latency, requests)
  local dur_s = summary.duration / 1000000
  local rps = dur_s > 0 and (summary.requests / dur_s) or 0
  local ok, p50, p99 = pcall(function()
    return latency:percentile(50), latency:percentile(99)
  end)
  if ok then
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"plugins\",\"req_s\":%.2f,\"p50_us\":%d,\"p99_us\":%d,\"dur_s\":%.2f}\n",
      rps, p50, p99, dur_s))
  else
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"plugins\",\"req_s\":%.2f,\"p50_us\":null,\"p99_us\":null,\"dur_s\":%.2f}\n",
      rps, dur_s))
  end
end
