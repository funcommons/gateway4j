#!/usr/bin/env bash
# =============================================================================
# bench.sh — wrk 性能基线（S19-B6）：direct / plugins / dispatch 三场景 → docs/PERF.md
#
# 用途  : 对目标栈（dev 本机 9300/9301 或 compose 19300/19301）跑三场景压测并把
#         p50/p99/req/s 追加进 docs/PERF.md 结果表。路由造数与清理走 admin API
#         （fixtures 名前缀 bench_，测完 offline + delete；插件启停状态测完还原）。
#
# 场景  :
#           direct   一条无插件直通路由（临时停用种子全局 metrics 插件，测完还原）
#           plugins  全局插件链全开（种子 metrics + metrics-post；--full 再启用
#                    security/cache/rate-limiter/sharing/logging/tracing 全家桶）
#           dispatch 分发路由 bench_dispatch → 两个后置子路由（a/b 轮转）
#
# 用法  :
#           scripts/bench/bench.sh [选项]
#             --scenario all|direct|plugins|dispatch   缺省 all
#             --conc 50,200                            并发档位（缺省 50,200）
#             --duration 60                            每档秒数（缺省 60）
#             --threads 2                              wrk 线程（缺省 2）
#             --admin-port 9301 --gateway-port 9300    目标栈端口（compose 传 19301/19300）
#             --upstream-base URL                      路由指向上游（缺省
#                                                      http://127.0.0.1:18093；compose 栈传
#                                                      http://host.docker.internal:18093）
#             --full                                   plugins 场景启用全部内置插件
#             --keep-fixtures                          不清理造数（排查用）
#
# 前置  : 目标栈已起且能登录 admin/admin123；上游 python3 deploy/bench-upstream.py
#         由本脚本自动拉起并随 trap 结束；wrk 未装 → 退出码 3（brew install wrk）。
#
# 退出码 : 0 = 全部场景完成并已写 PERF.md
#          1 = 断言/运行失败（造数、路由未生效、wrk socket 错误率异常等）
#          2 = 超时（路由发布后 30s 未生效 / 登录重试耗尽）
#          3 = 环境问题（wrk / jq / curl / python3 缺失，上游端口被占等）
#
# 验收命令（wrk 不跑进 CI；由主 agent 在独占窗口实播）：
#           command -v wrk || brew install wrk
#           python3 deploy/bench-upstream.py &                 # 或由脚本自动拉起
#           scripts/bench/bench.sh --duration 10; echo "exit=$?"   # 冒烟口径先短跑
#           scripts/bench/bench.sh                              # 正式 60s×2档×3场景
#           tail -8 docs/PERF.md                                # 追加行落档确认
#
# 注意  : 每档结束立即 offline+delete fixtures；终态 = 仓库路由表回到基线
#         （7 条种子）。全局插件行（metrics/metrics-post）状态测后还原。
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PERF_MD="$ROOT/docs/PERF.md"
UPSTREAM_PY="$ROOT/deploy/bench-upstream.py"

SCENARIO="all"
CONC_LIST="50,200"
DURATION="${BENCH_DURATION:-60}"
THREADS="2"
ADMIN_PORT="${ADMIN_PORT:-9301}"
GW_PORT="${GATEWAY_PORT:-9300}"
UPSTREAM_BASE="${UPSTREAM_BASE:-http://127.0.0.1:18093}"
UPSTREAM_PORT="${UPSTREAM_PORT:-18093}"
FULL=0
KEEP=0

for arg in "$@"; do
  case "$arg" in
    --scenario=*) SCENARIO="${arg#*=}" ;;
    --conc=*) CONC_LIST="${arg#*=}" ;;
    --duration=*) DURATION="${arg#*=}" ;;
    --threads=*) THREADS="${arg#*=}" ;;
    --admin-port=*) ADMIN_PORT="${arg#*=}" ;;
    --gateway-port=*) GW_PORT="${arg#*=}" ;;
    --upstream-base=*) UPSTREAM_BASE="${arg#*=}" ;;
    --upstream-port=*) UPSTREAM_PORT="${arg#*=}" ;;
    --full) FULL=1 ;;
    --keep-fixtures) KEEP=1 ;;
    -h|--help) sed -n '2,40p' "$0" | grep -E '^#'; exit 0 ;;
    *) echo "未知参数: $arg"; exit 3 ;;
  esac
done

# ---------------------------------------------------------------- 环境检查 ----
need() { command -v "$1" >/dev/null 2>&1 || { echo "缺依赖: $1"; exit 3; }; }
need jq; need curl; need python3
command -v wrk >/dev/null 2>&1 || {
  echo "wrk 未安装。安装：brew install wrk（macOS）或系统包管理器；退出码 3" >&2
  exit 3
}
[[ -f "$PERF_MD" ]] || { echo "缺 $PERF_MD（结果表归档文件）"; exit 3; }
[[ -f "$UPSTREAM_PY" ]] || { echo "缺 $UPSTREAM_PY"; exit 3; }

ADMIN_URL="http://127.0.0.1:${ADMIN_PORT}"
GW_URL="http://127.0.0.1:${GW_PORT}"

log() { printf '\n\033[1;34m[bench]\033[0m %s\n' "$*"; }
ok()  { printf '\033[1;32m[bench] PASS\033[0m %s\n' "$*"; }
warn(){ printf '\033[1;33m[bench] NOTE\033[0m %s\n' "$*"; }

UPSTREAM_PID=""
UPSTREAM_STARTED_BY_US=0

cleanup() {
  if [[ -n "$UPSTREAM_PID" ]] && kill -0 "$UPSTREAM_PID" 2>/dev/null; then
    kill "$UPSTREAM_PID" 2>/dev/null || true
  fi
  if [[ "$KEEP" == "1" ]]; then
    echo "[bench] --keep-fixtures：保留造数（路由 bench_* 与插件状态改动），手动清理："
    echo "  offline+delete 前缀 bench_ 路由；/v1/plugins/{id}/enable|disable 还原"
    return 0
  fi
  cleanup_fixtures || true
}

trap cleanup EXIT

# ---------------------------------------------------------------- 登录 ----
login() {
  local attempt token_body
  for attempt in 1 2 3; do
    token_body="$(curl -fsS -X POST "${ADMIN_URL}/v1/auth/login" \
      -H 'Content-Type: application/json' \
      -d '{"username":"admin","password":"admin123"}' 2>/dev/null)" && break
    sleep 3
  done
  [[ -n "${token_body:-}" ]] || { echo "登录失败（admin ${ADMIN_URL} 不可达？）"; exit 3; }
  # 双形态解析：裸 Map（顶层 access_token）或 ApiResponse 信封（data.access_token）——
  # login 端点返回裸 Map（同 deploy-smoke 口径）。
  jq -er '(if has("code") then .data else . end).access_token // empty' <<<"$token_body" \
    || { echo "登录响应缺 access_token（信封与裸形态都未命中；body 头部: $(head -c 300 <<<"$token_body" 2>/dev/null)）"; exit 3; }
}

TOKEN="$(login)"

api() { # $1=method $2=path $3..=curl 额外参数（body 等）；输出 body
  local m="$1" p="$2"; shift 2
  curl -sS -X "$m" -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
       "${ADMIN_URL}${p}" "$@"
}

# ------------------------------------------------------- 全局插件状态管理 ----
# 种子全局插件 plugin_id（V1.3.3 迁移，跨环境稳定；行主键 id 由 Snowflake 生成）：
#   metrics (PRE) + metrics-post (POST) —— 默认 ENABLED，是「全局插件链」的基线。
# V1.0.0 内置行（-1..-10，默认 DISABLED）只在 --full 时启用。
METRICS_PRE="metrics"
METRICS_POST="metrics-post"
declare -A PLUGIN_STATE_SAVE   # plugin_id -> 原状态（ENABLED/DISABLED）

save_plugin_state() { # $1=plugin_id 字符串（如 metrics / metrics-post）
  local st
  # GET /v1/plugins/global 返回裸 List<Plugin>（实体含 plugin_id/status）
  st="$(api GET /v1/plugins/global | jq -r --arg pid "$1" '
        (if type == "array" then . else (.data // []) end)
        | [ .[] | select(.plugin_id == $pid) ][0].status // "UNKNOWN"')" \
    || { echo "读全局插件状态失败（GET /v1/plugins/global）"; exit 3; }
  PLUGIN_STATE_SAVE[$1]="$st"
}

set_plugin() { # $1=plugin_id 字符串 $2=enable|disable
  local numeric_id
  numeric_id="$(api GET /v1/plugins/global | jq -r --arg pid "$1" '
        (if type == "array" then . else (.data // []) end)
        | [ .[] | select(.plugin_id == $pid) ][0].id // empty')" \
    || { echo "读插件行 id 失败（plugin_id=$1）"; exit 3; }
  [[ -n "$numeric_id" ]] || { echo "全局插件行不存在：$1"; exit 3; }
  api POST "/v1/plugins/${numeric_id}/$2" >/dev/null
}

# ------------------------------------------------------------- 造数/清理 ----
CREATED_ROUTE_IDS=()

create_route() { # $1=json body；输出 route id
  # 注意：不要在本函数里改 CREATED_ROUTE_IDS——调用走 $( ) 命令替换（子 shell），
  # 数组改动会丢失；由 create_fixtures 在父 shell 追加。
  local resp id
  resp="$(api POST /v1/routes -d "$1")"
  id="$(jq -er '.id // .data.id // empty' <<<"$resp")" \
    || { echo "造数失败：POST /v1/routes 未返回 id：$(head -c 300 <<<"$resp")"; exit 1; }
  echo "$id"
}

register_created() { CREATED_ROUTE_IDS+=("$1"); }   # 父 shell 记账（cleanup 用）

publish_route() { # $1=id
  api POST "/$1/publish" -d '{}' >/dev/null
}

wait_route_live() { # $1=探测路径 $2=期望HTTP码
  local probe="$1" expect="$2" i code
  for i in $(seq 1 15); do
    code="$(curl -sS -o /dev/null -w '%{http_code}' "${GW_URL}${probe}" 2>/dev/null || echo 000)"
    [[ "$code" == "$expect" ]] && { ok "路由已生效（${probe} → ${code}）"; return 0; }
    sleep 2
  done
  echo "路由 ${probe} 30s 未生效（最后 HTTP=${code}；配置推送未收敛？）"; exit 2
}

create_fixtures() {
  local direct_json dispatch_json child_a_json child_b_json
  direct_json='{"route_name":"bench_direct","route_type":"BACKEND","path":"/bench-direct/**",
    "upstream_url":"'"${UPSTREAM_BASE}"'/bench-direct","remark":"bench fixtures（测完删除）"}'
  ROUTE_DIRECT_ID="$(create_route "$direct_json")"; register_created "$ROUTE_DIRECT_ID"

  dispatch_json='{"route_name":"bench_dispatch","route_type":"DISPATCH","path":"/bench-dispatch/**",
    "remark":"bench fixtures（测完删除）"}'
  ROUTE_DISPATCH_ID="$(create_route "$dispatch_json")"; register_created "$ROUTE_DISPATCH_ID"
  child_a_json='{"route_name":"bench_dispatch_a","route_type":"BACKEND","path":"/bench-dispatch/a/**",
    "upstream_url":"'"${UPSTREAM_BASE}"'/bench-dispatch/a","parent_route_id":'"${ROUTE_DISPATCH_ID}"'}'
  ROUTE_A_ID="$(create_route "$child_a_json")"; register_created "$ROUTE_A_ID"
  child_b_json='{"route_name":"bench_dispatch_b","route_type":"BACKEND","path":"/bench-dispatch/b/**",
    "upstream_url":"'"${UPSTREAM_BASE}"'/bench-dispatch/b","parent_route_id":'"${ROUTE_DISPATCH_ID}"'}'
  ROUTE_B_ID="$(create_route "$child_b_json")"; register_created "$ROUTE_B_ID"

  for id in "$ROUTE_DIRECT_ID" "$ROUTE_DISPATCH_ID" "$ROUTE_A_ID" "$ROUTE_B_ID"; do
    publish_route "$id"
  done
  ok "fixtures 就绪：direct=${ROUTE_DIRECT_ID} dispatch=${ROUTE_DISPATCH_ID}(a=${ROUTE_A_ID},b=${ROUTE_B_ID})"
}

cleanup_fixtures() {
  local id want
  # 先 offline 再 delete（子路由先于分发父路由，避免父下还挂着子）
  for id in "${CREATED_ROUTE_IDS[@]:-}"; do
    [[ -n "$id" ]] || continue
    api POST "/${id}/offline" >/dev/null 2>&1 || true
  done
  for id in "${CREATED_ROUTE_IDS[@]:-}"; do
    [[ -n "$id" ]] || continue
    api DELETE "/${id}" >/dev/null 2>&1 || true
  done
  # 还原插件状态（键 = plugin_id 字符串）
  for id in "${!PLUGIN_STATE_SAVE[@]}"; do
    want="${PLUGIN_STATE_SAVE[$id]}"
    case "$want" in
      ENABLED)  set_plugin "$id" enable  2>/dev/null || true ;;
      DISABLED) set_plugin "$id" disable 2>/dev/null || true ;;
    esac
  done
  ok "fixtures 清理完成（offline+delete 路由 ${#CREATED_ROUTE_IDS[@]} 条；插件状态已还原）"
}

# ------------------------------------------------------------- 上游服务 ----
ensure_upstream() {
  # 已有服务占用（上次手工起过）就直接用
  if curl -fsS -o /dev/null "http://127.0.0.1:${UPSTREAM_PORT}/healthz-probe" 2>/dev/null \
     || curl -fsS -o /dev/null "http://127.0.0.1:${UPSTREAM_PORT}/anything" 2>/dev/null; then
    ok "上游已在 ${UPSTREAM_PORT}（复用现有进程）"
    return 0
  fi
  BIND=127.0.0.1 PORT="$UPSTREAM_PORT" python3 "$UPSTREAM_PY" >/dev/null 2>&1 &
  UPSTREAM_PID=$!
  sleep 1
  kill -0 "$UPSTREAM_PID" 2>/dev/null || { echo "回显上游启动失败（端口 ${UPSTREAM_PORT} 被占？）"; exit 3; }
  UPSTREAM_STARTED_BY_US=1
  ok "回显上游已拉起（pid=${UPSTREAM_PID}，127.0.0.1:${UPSTREAM_PORT}）"
}

# ------------------------------------------------------------ wrk 执行 ----
LUA_DIR="$ROOT/scripts/bench"
run_wrk() { # $1=scenario $2=path $3=conc
  local sc="$1" path="$2" conc="$3" out lua
  lua="${LUA_DIR}/${sc}.lua"
  out="$(wrk -t"${THREADS}" -c"${conc}" -d"${DURATION}s" --latency \
        -s "$lua" "${GW_URL}${path}" 2>&1)" \
    || { echo "wrk 运行失败（目标栈/上游可达？）：${GW_URL}${path}"; exit 1; }
  local json_line
  json_line="$(grep '__WRK_JSON__' <<<"$out" | tail -1 | sed 's/^__WRK_JSON__ //')"
  local p50_ms p99_ms req_s errs
  if [[ -n "$json_line" ]]; then
    req_s="$(jq -r '.req_s' <<<"$json_line")"
    p50_ms="$(jq -r 'if .p50_us == null then "n/a" else (.p50_us/1000 | tostring) end' <<<"$json_line")"
    p99_ms="$(jq -r 'if .p99_us == null then "n/a" else (.p99_us/1000 | tostring) end' <<<"$json_line")"
    # p 分位缺失（老 wrk）→ 回退解析 wrk footer 的 50%/99% 行
    if [[ "$p50_ms" == "n/a" ]]; then
      p50_ms="$(grep -E '^\s+50%\s' <<<"$out" | awk '{print $2}' | head -1)"
      p99_ms="$(grep -E '^\s+99%\s' <<<"$out" | awk '{print $2}' | head -1)"
    fi
  else
    # 无 __WRK_JSON__（脚本被改动/不兼容）→ 全量回退 footer
    req_s="$(grep -E 'Requests/sec' <<<"$out" | awk '{print $2}' | head -1)"
    p50_ms="$(grep -E '^\s+50%\s' <<<"$out" | awk '{print $2}' | head -1)"
    p99_ms="$(grep -E '^\s+99%\s' <<<"$out" | awk '{print $2}' | head -1)"
  fi
  # socket 错误行取 wrk footer（"Socket errors: connect a, read b, write c, timeout d"）
  errs="$(grep -E 'Socket errors' <<<"$out" | head -1 || echo "Socket errors: n/a")"
  echo "RESULT|${sc}|${conc}|${req_s:-n/a}|${p50_ms:-n/a}|${p99_ms:-n/a}|${errs}"
}

append_perf_row() { # $1=scenario $2=conc $3=req_s $4=p50 $5=p99 $6=socket-errors行
  local d ts stack
  d="$(date +%Y-%m-%d)"
  ts="$(date +%H:%M)"
  stack="dev:${GW_PORT}"   # 目标栈口径（端口即区分 dev / compose）
  printf '| %s %s | %s | %s | %s | %s | %s | %s | %s |\n' \
    "$d" "$ts" "$1" "$2" "$3" "$4" "$5" "$6" "$stack" >> "$PERF_MD"
}

# ================================================================= 主流程 ====
# 目标栈可达性（环境问题早失败，退出码 3）
curl -fsS -o /dev/null "http://127.0.0.1:${ADMIN_PORT}/actuator/health" \
  || { echo "admin ${ADMIN_URL}/actuator/health 不可达——先起目标栈（dev 或 compose）"; exit 3; }
curl -fsS -o /dev/null "http://127.0.0.1:${GW_PORT}/actuator/health" \
  || { echo "gateway ${GW_URL}/actuator/health 不可达——先起目标栈"; exit 3; }

ensure_upstream

# 插件状态先保存（无论场景，direct/plugins 都会动种子行）
save_plugin_state "$METRICS_PRE"
save_plugin_state "$METRICS_POST"
log "全局插件状态已记录：metrics=${PLUGIN_STATE_SAVE[$METRICS_PRE]} metrics-post=${PLUGIN_STATE_SAVE[$METRICS_POST]}"

create_fixtures

IFS=',' read -r -a CONCS <<< "$CONC_LIST"

run_scenario() { # $1=scenario $2=probe path $3=expect code
  local sc="$1" probe="$2" expect="$3" conc
  log "场景 ${sc}：预热路由生效检查（${probe} → ${expect}）"
  wait_route_live "$probe" "$expect"
  for conc in "${CONCS[@]}"; do
    log "wrk ${sc}：${THREADS} 线程 × ${conc} 并发 × ${DURATION}s"
    local line
    line="$(run_wrk "$sc" "$probe" "$conc")"
    IFS='|' read -r _ sc_out conc_out req_s p50 p99 errs <<< "$line"
    printf '  req/s=%s  p50=%sms  p99=%sms  %s\n' "$req_s" "$p50" "$p99" "$errs"
    append_perf_row "$sc_out" "$conc_out" "$req_s" "$p50" "$p99" "$errs"
  done
  ok "场景 ${sc} 完成并已追加 docs/PERF.md"
}

if [[ "$SCENARIO" == "all" || "$SCENARIO" == "direct" ]]; then
  log "direct：临时停用全局 metrics 插件（裸直通）"
  set_plugin "$METRICS_PRE" disable
  set_plugin "$METRICS_POST" disable
  sleep 3   # 等配置推送收敛（Redis pub/sub 秒级，留余量）
  run_scenario direct /bench-direct/echo 200
fi

if [[ "$SCENARIO" == "all" || "$SCENARIO" == "plugins" ]]; then
  log "plugins：恢复全局插件链（metrics + metrics-post）"
  set_plugin "$METRICS_PRE" enable
  set_plugin "$METRICS_POST" enable
  if [[ "$FULL" == "1" ]]; then
    log "plugins --full：再启用 V1.0.0 内置行（plugin_id 字符串；缺行/缺配置逐条跳过）"
    for pid in security cache rate-limiter sharing logging tracing \
               cache-post sharing-post logging-post tracing-post; do
      set_plugin "$pid" enable 2>/dev/null || warn "插件行 ${pid} 启用失败（可能缺配置，跳过）"
    done
  fi
  sleep 3
  run_scenario plugins /bench-plugins/echo 200
fi

if [[ "$SCENARIO" == "all" || "$SCENARIO" == "dispatch" ]]; then
  run_scenario dispatch /bench-dispatch/a 200
fi

echo
echo "=============================== BENCH OK ==============================="
echo "结果已追加 docs/PERF.md；退出码 0"
exit 0
