-- =============================================================================
-- direct.lua — wrk 场景 1：直通路由（无插件链）
--
-- 用途  : 打 bench.sh 造出的 bench_direct 直通路由（全局插件链被临时停用），
--         测「SCG 路由匹配 + 转发 + 回显上游」的裸吞吐/延迟基线。
-- 用法  : 由 bench.sh 调用（也可手工）：
--           wrk -t2 -c50 -d60s --latency -s scripts/bench/direct.lua \
--               http://127.0.0.1:9300/bench-direct/echo
-- 输出  : 额外打印一行 __WRK_JSON__ {...}（bench.sh 用它抽 p50/p99/req/s；
--         缺失时 bench.sh 回退解析 wrk 人类可读 footer）。
-- 说明  : 只设 path 与 header，不改请求体（GET 无体）。
-- =============================================================================

-- 固定路径：命中 bench_direct 路由（/bench-direct/** → 回显上游）
wrk.path = "/bench-direct/echo"
wrk.method = "GET"
wrk.body = nil
wrk.headers["Accept"] = "application/json"
-- 压测客户端标记（与真实流量区分；上游回显体里会带出来，便于事后对账）
wrk.headers["X-Trace-Id"] = "bench-direct"

-- done()：wrk 结束时回调。latency 是 wrk 的 stats userdata，
-- latency:percentile(p) 返回第 p 百分位的微秒值（wrk src/stats.c 提供的方法）。
function done(summary, latency, requests)
  local dur_s = summary.duration / 1000000
  local rps = dur_s > 0 and (summary.requests / dur_s) or 0
  local ok, p50, p99 = pcall(function()
    return latency:percentile(50), latency:percentile(99)
  end)
  if ok then
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"direct\",\"req_s\":%.2f,\"p50_us\":%d,\"p99_us\":%d,\"dur_s\":%.2f}\n",
      rps, p50, p99, dur_s))
  else
    -- 老版本 wrk 无 percentile 方法：只输出吞吐，p 分位由 bench.sh 回退解析 footer
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"direct\",\"req_s\":%.2f,\"p50_us\":null,\"p99_us\":null,\"dur_s\":%.2f}\n",
      rps, dur_s))
  end
end
