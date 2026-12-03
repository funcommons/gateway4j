#!/usr/bin/env bash
# =============================================================================
# soak.sh — 稳定性浸泡（S19-B6）：默认 120 分钟，每 60s 打流量 + 采样写 CSV + 终局判定
#
# 用途  : 对目标栈做 2 小时浸泡：每 60 秒对网关打 100 个请求，采集
#           - admin / gateway 的 /actuator/health
#           - gateway /actuator/prometheus 的 jvm_memory_used_bytes(heap) 与
#             gateway4j_requests_errors_total
#           - admin /v1/monitor/routes/traffic-summary 的 errors 增量（对照口径）
#         写 CSV 到 /tmp/gw4j-soak-<ts>.csv；结束打印汇总并给出判定。
#
# 用法  :
#           scripts/soak.sh                               # 120 分钟（后台跑请 nohup）
#           DURATION_MIN=15 scripts/soak.sh               # 短跑
#           GATEWAY_URL=http://127.0.0.1:19300 ADMIN_URL=http://127.0.0.1:19301 scripts/soak.sh
#           SOAK_PATH=/bench-direct/echo scripts/soak.sh  # 打自建直通路由（bench 造数）
#         环境变量：DURATION_MIN（缺省 120）、INTERVAL_SEC（缺省 60）、
#           REQUESTS_PER_ROUND（缺省 100）、SOAK_PATH（缺省 /api/order/1）、
#           SOAK_ALLOW_ERRORS=1（错误增量非零降级为警告，仍退出 0——仅当「打的是
#           必然 502 的路径且这是预期」时使用，结果里会显著标注）。
#
# 退出码 : 0 = 零 health 失败 且 错误增量为 0（或 SOAK_ALLOW_ERRORS=1 时的放宽判定）
#          1 = 出现 health 失败 或 错误增量 > 0 或 内存单调增长 > 20%
#          3 = 环境问题（curl/jq/awk 缺失、目标栈不可达、登录失败）
#          2 = 保留（本脚本无独立超时语义；单轮采样超时按该轮失败计）
#
# 判定口径 : 错误增量取 gateway prometheus 的 gateway4j_requests_errors_total
#           终值 − 初值（counter 单调，重启会归零——soak 期间 gateway 重启本身
#           就判失败：见 health 失败）。内存峰值 = jvm_memory_used_bytes(heap)
#           最大值；「单调增长」= 终值 > 初值 × 1.2 且全程未回落（回落视为正常
#           GC 锯齿，不误报）。
#
# 验收命令（独占窗口实播，不与 mvn Testcontainers 并行）：
#           scripts/deploy-smoke.sh                # 先确保栈健康
#           scripts/soak.sh; echo "exit=$?"        # 期望 120 分钟后 exit=0
#           DURATION_MIN=10 scripts/soak.sh        # 快速档
#
# 注意  : 缺省路径 /api/order/1 指向种子 order_service（无上游 → 502/50200），
#         这会让「错误增量 = 0」的判定失败——这是设计而非缺陷：正式 soak 必须把
#         上游起起来（python3 deploy/bench-upstream.py + scripts/bench/bench.sh
#         造一条 bench_direct 路由，SOAK_PATH=/bench-direct/echo），否则请显式
#         SOAK_ALLOW_ERRORS=1 并在结果记录中注明。CSV 常驻 /tmp 不清理（自判断）。
# =============================================================================
set -euo pipefail

DURATION_MIN="${DURATION_MIN:-120}"
INTERVAL_SEC="${INTERVAL_SEC:-60}"
REQUESTS_PER_ROUND="${REQUESTS_PER_ROUND:-100}"
SOAK_PATH="${SOAK_PATH:-/api/order/1}"
ALLOW_ERRORS="${SOAK_ALLOW_ERRORS:-0}"
ADMIN_URL="${ADMIN_URL:-http://127.0.0.1:9301}"
GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:9300}"

need() { command -v "$1" >/dev/null 2>&1 || { echo "缺依赖: $1"; exit 3; }; }
need curl; need jq; need awk; need date

log()  { printf '\n\033[1;34m[soak]\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m[soak] PASS\033[0m %s\n' "$*"; }

CSV="/tmp/gw4j-soak-$(date +%Y%m%d-%H%M%S).csv"

# ---- 环境检查 ----
curl -fsS -o /dev/null "${ADMIN_URL}/actuator/health" || { echo "admin ${ADMIN_URL} 不可达"; exit 3; }
curl -fsS -o /dev/null "${GATEWAY_URL}/actuator/health" || { echo "gateway ${GATEWAY_URL} 不可达"; exit 3; }
curl -fsS "${GATEWAY_URL}/actuator/prometheus" | grep -q '^jvm_memory_used_bytes' \
  || { echo "gateway prometheus 端点异常（缺 jvm_memory_used_bytes）"; exit 3; }

# ---- 登录（traffic-summary 需要 token）----
# AuthController#login 返回裸 Map（顶层即 access_token，无 ApiResponse 信封）；
# 与 deploy-smoke 同口径双形态解析（有 code 键=信封取 .data，否则取顶层）。
LOGIN="$(curl -fsS -X POST "${ADMIN_URL}/v1/auth/login" -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}')"
TOKEN="$(jq -er '(if has("code") then .data else . end).access_token // empty' <<<"$LOGIN")" \
  || { echo "登录失败"; exit 3; }

TOTAL_ROUNDS=$(( DURATION_MIN * 60 / INTERVAL_SEC ))
log "浸泡开始：${DURATION_MIN} 分钟 × ${INTERVAL_SEC}s = ${TOTAL_ROUNDS} 轮；每轮 ${REQUESTS_PER_ROUND} 请求 → ${GATEWAY_URL}${SOAK_PATH}"
log "CSV: ${CSV}"
echo "ts,round,gw_health,admin_health,jvm_heap_used_bytes,errors_total,summary_errors,req_2xx,req_non2xx" > "$CSV"

# ---- 采样函数 ----
gw_health()   { curl -fsS -o /dev/null -m 10 "${GATEWAY_URL}/actuator/health" 2>/dev/null && echo UP || echo DOWN; }
admin_health(){ curl -fsS -o /dev/null -m 10 "${ADMIN_URL}/actuator/health" 2>/dev/null && echo UP || echo DOWN; }

jvm_heap() {
  curl -fsS -m 10 "${GATEWAY_URL}/actuator/prometheus" 2>/dev/null \
    | awk '/^jvm_memory_used_bytes\{area="heap"/ {s += $NF} END {printf "%.0f", s + 0}'
}

errors_total() {
  curl -fsS -m 10 "${GATEWAY_URL}/actuator/prometheus" 2>/dev/null \
    | awk '/^gateway4j_requests_errors_total/ {s += $NF} END {printf "%.0f", s + 0}'
}

summary_errors() {
  curl -fsS -m 15 -H "Authorization: Bearer ${TOKEN}" \
    "${ADMIN_URL}/v1/monitor/routes/traffic-summary" 2>/dev/null \
    | jq -r '[.data[]?.errors // 0] | add // 0' 2>/dev/null || echo 0
}

# ---- 初值 ----
ERRORS_BASE="$(errors_total)"
SUMMARY_BASE="$(summary_errors)"
HEAP_FIRST=""
HEAP_LAST=""
HEAP_MAX=0
HEAP_MONOTONE=1          # 全程未见回落则视为单调
HEAP_LAST_NONZERO=0
HEALTH_FAILS=0
ROUND=0

log "基线：errors_total=${ERRORS_BASE} summary_errors=${SUMMARY_BASE}"

trap 'printf "\n[soak] 中断——已完成 %s/%s 轮，CSV 在 %s\n" "$ROUND" "$TOTAL_ROUNDS" "$CSV"' INT TERM

while (( ROUND < TOTAL_ROUNDS )); do
  ROUND=$((ROUND + 1))
  GH="$(gw_health)"; AH="$(admin_health)"
  [[ "$GH" == "UP" && "$AH" == "UP" ]] || HEALTH_FAILS=$((HEALTH_FAILS + 1))

  # 打流量：串行 100 个（curl keep-alive 复用）；统计 2xx / 非 2xx
  REQ_2XX=0; REQ_NON2XX=0
  for _ in $(seq 1 "$REQUESTS_PER_ROUND"); do
    code="$(curl -sS -o /dev/null -w '%{http_code}' -m 35 "${GATEWAY_URL}${SOAK_PATH}" 2>/dev/null || echo 000)"
    case "$code" in 2*) REQ_2XX=$((REQ_2XX + 1)) ;; *) REQ_NON2XX=$((REQ_NON2XX + 1)) ;; esac
  done

  HEAP="$(jvm_heap)"; ERRS="$(errors_total)"; SERRS="$(summary_errors)"
  echo "$(date +%Y-%m-%dT%H:%M:%S),${ROUND},${GH},${AH},${HEAP},${ERRS},${SERRS},${REQ_2XX},${REQ_NON2XX}" >> "$CSV"

  # 内存单调性：只在「上一非零值→当前」都非零且当前 < 上一值时认定回落
  if (( HEAP > 0 )); then
    if [[ -z "$HEAP_FIRST" ]]; then HEAP_FIRST="$HEAP"; fi
    HEAP_LAST="$HEAP"
    (( HEAP > HEAP_MAX )) && HEAP_MAX="$HEAP"
    if (( HEAP_LAST_NONZERO > 0 && HEAP < HEAP_LAST_NONZERO )); then
      HEAP_MONOTONE=0
    fi
    HEAP_LAST_NONZERO="$HEAP"
  fi

  printf '[%s/%s] gw=%s admin=%s heap=%s errors=%s(+%s) summary=%s 2xx=%s non2xx=%s\n' \
    "$ROUND" "$TOTAL_ROUNDS" "$GH" "$AH" "$HEAP" "$ERRS" \
    "$(( ERRS - ERRORS_BASE ))" "$SERRS" "$REQ_2XX" "$REQ_NON2XX"

  (( ROUND < TOTAL_ROUNDS )) && sleep "$INTERVAL_SEC"
done

trap - INT TERM

# ---- 汇总判定 ----
ERROR_DELTA=$(( ERRS - ERRORS_BASE ))
SUMMARY_DELTA=$(( SERRS - SUMMARY_BASE ))
log "汇总"
echo "  轮数          : ${ROUND}/${TOTAL_ROUNDS}"
echo "  health 失败   : ${HEALTH_FAILS}"
echo "  prometheus 错误增量 : ${ERROR_DELTA}（基线 ${ERRORS_BASE}）"
echo "  traffic-summary 错误增量 : ${SUMMARY_DELTA}（基线 ${SUMMARY_BASE}）"
echo "  heap 峰值     : ${HEAP_MAX} bytes（$(( HEAP_MAX / 1024 / 1024 )) MiB）"
if [[ -n "$HEAP_FIRST" && -n "$HEAP_LAST" && "$HEAP_FIRST" -gt 0 ]]; then
  GROWTH_PCT=$(( (HEAP_LAST - HEAP_FIRST) * 100 / HEAP_FIRST ))
  echo "  heap 初值→终值: ${HEAP_FIRST} → ${HEAP_LAST}（${GROWTH_PCT}%）；单调未回落=${HEAP_MONOTONE}"
else
  GROWTH_PCT=0
  echo "  heap 初值→终值: 采样不足"
fi
echo "  CSV           : ${CSV}"

RC=0
if (( HEALTH_FAILS > 0 )); then
  echo "判定: FAIL（health 失败 ${HEALTH_FAILS} 次）"; RC=1
fi
if (( ERROR_DELTA > 0 )); then
  if [[ "$ALLOW_ERRORS" == "1" ]]; then
    echo "判定: 警告（错误增量 ${ERROR_DELTA}，SOAK_ALLOW_ERRORS=1 放宽为不判负——结果记录必须注明）"
  else
    echo "判定: FAIL（错误增量 ${ERROR_DELTA} > 0；若 502 是预期，见头注 SOAK_ALLOW_ERRORS）"; RC=1
  fi
fi
if (( HEAP_MONOTONE == 1 && GROWTH_PCT > 20 )); then
  echo "判定: FAIL（heap 单调增长 ${GROWTH_PCT}% > 20%，疑似泄漏）"; RC=1
fi

if (( RC == 0 )); then
  ok "SOAK OK（零 health 失败、错误增量 0、无单调内存增长）"
else
  echo "SOAK FAILED——保留 CSV 供归档：${CSV}"
fi
exit "$RC"
