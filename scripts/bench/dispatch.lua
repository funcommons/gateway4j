-- =============================================================================
-- dispatch.lua — wrk 场景 3：分发路由（DISPATCH → 子路由决策）
--
-- 用途  : 打 bench_dispatch 分发路由（/bench-dispatch/** 分发到两个后置子路由），
--         测「分发条件决策 + 嵌套路由解析」的开销对比 direct/plugins。
-- 用法  : 由 bench.sh 调用（也可手工）：
--           wrk -t2 -c200 -d60s --latency -s scripts/bench/dispatch.lua \
--               http://127.0.0.1:9300/bench-dispatch/a
-- 输出  : __WRK_JSON__ {...} 一行（同 direct.lua 口径）。
-- 说明  : request() 在 a/b 两个子分支间轮转，两个分发分支都被压到；
--         只设 path 与 header（path 逐请求变化）。
-- =============================================================================

-- request() 每个请求调用一次：在两个分发分支间轮转
local counter = 0
function request()
  counter = counter + 1
  if counter % 2 == 0 then
    wrk.path = "/bench-dispatch/a"
  else
    wrk.path = "/bench-dispatch/b"
  end
  wrk.method = "GET"
  wrk.headers["Accept"] = "application/json"
  wrk.headers["X-Trace-Id"] = "bench-dispatch"
  return wrk.format()
end

function done(summary, latency, requests)
  local dur_s = summary.duration / 1000000
  local rps = dur_s > 0 and (summary.requests / dur_s) or 0
  local ok, p50, p99 = pcall(function()
    return latency:percentile(50), latency:percentile(99)
  end)
  if ok then
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"dispatch\",\"req_s\":%.2f,\"p50_us\":%d,\"p99_us\":%d,\"dur_s\":%.2f}\n",
      rps, p50, p99, dur_s))
  else
    io.write(string.format(
      "__WRK_JSON__ {\"scenario\":\"dispatch\",\"req_s\":%.2f,\"p50_us\":null,\"p99_us\":null,\"dur_s\":%.2f}\n",
      rps, dur_s))
  end
end
