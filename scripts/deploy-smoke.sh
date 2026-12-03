#!/usr/bin/env bash
# =============================================================================
# deploy-smoke.sh — 全新库部署冒烟（S19-B3）：空库 → admin(Flyway) → gateway → 通流量
#
# 用途  : 用 deploy/docker-compose.yml 起一套随机密钥的完整栈，验证「生产形态从零
#         到可用」全链路：Flyway 迁移、凭证注入、路由装载、错误语义、监控大盘、
#         大盘 SSE。另含 --mode=order-check：单独把 gateway 先于 admin 拉起，
#         可执行地证明「表不存在时 gateway 快速失败」（部署顺序雷）。
#
# 用法  :
#           scripts/deploy-smoke.sh                    # 全量冒烟（默认模式）
#           scripts/deploy-smoke.sh --mode=order-check # 只验证部署顺序雷（缓存构建约 15s、冷构建数分钟）
#           scripts/deploy-smoke.sh --keep             # 结束后保留栈（排查用，需手动
#                                                      # docker compose -p gw4j-smoke down -v）
#         可选环境变量：PROJECT（compose 项目名，缺省 gw4j-smoke）。
#
# 退出码 : 0 = 全部断言通过（打印 SMOKE OK）
#          1 = 断言失败（含 order-check 下 gateway 未快速失败）
#          2 = 等待容器 healthy 超时（300s）
#          3 = 环境问题（缺 docker/jq/curl/openssl、缺 fat jar、compose 文件缺失）
#
# 验收命令（T 不能跑时由主 agent 在独占窗口实播；需 Docker 与已构建的 fat jar）：
#           mvn clean package -pl gateway4j-admin-boot,gateway4j-gateway-boot -am -DskipTests
#           scripts/deploy-smoke.sh; echo "exit=$?"        # 期望 exit=0 且末行 SMOKE OK
#           scripts/deploy-smoke.sh --mode=order-check; echo "exit=$?"   # 期望 exit=0
#
# 注意  : 本脚本会在 deploy/ 之外写临时 .env（mktemp）并执行 docker compose
#         up/down；结束（含失败）自动 down -v 清理（--keep 时保留栈与 env，但
#         override 文件总是删——无密钥，且 BSD mktemp 模板 X 必须在结尾，否则二次
#         运行 File exists），不碰本机 9300/9301 开发实例（随机宿主端口 20000~39999）。
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/docker-compose.yml"
MODE="full"
KEEP=0
PROJECT="${PROJECT:-gw4j-smoke}"
WAIT_TIMEOUT_S="${WAIT_TIMEOUT_S:-300}"

# ---------------------------------------------------------------- 参数解析 ----
for arg in "$@"; do
  case "$arg" in
    --mode=order-check) MODE="order-check" ;;
    --mode=full) MODE="full" ;;
    --keep) KEEP=1 ;;
    -h|--help) sed -n '2,30p' "$0" | grep -E '^#' ; exit 0 ;;
    *) echo "未知参数: $arg"; exit 3 ;;
  esac
done

# ---------------------------------------------------------------- 环境检查 ----
need() { command -v "$1" >/dev/null 2>&1 || { echo "缺依赖: $1（环境问题，退出码 3）"; exit 3; }; }
need docker; need jq; need curl; need openssl
docker compose version >/dev/null 2>&1 || { echo "缺 docker compose 插件"; exit 3; }
[[ -f "$COMPOSE_FILE" ]] || { echo "找不到 $COMPOSE_FILE"; exit 3; }
for jar in "$ROOT/gateway4j-admin-boot/target/gateway4j-admin-boot.jar" \
           "$ROOT/gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar"; do
  [[ -f "$jar" ]] || { echo "缺 fat jar: $jar —— 先跑 mvn clean package -DskipTests"; exit 3; }
done

ENV_FILE="$(mktemp /tmp/gw4j-smoke-env.XXXXXX)"
# order-check 专用 override：关掉 gateway 的 restart 策略——compose 的
# unless-stopped 会把「启动即崩」自动重启成 running，掩盖非零退出码。
# 模板 XXXXXX 必须放结尾：macOS BSD mktemp 对「X 不在结尾」的模板按字面名建文件，
# 二次运行 File exists 直接 exit 1（compose -f 不看后缀，不写 .yml）。
OVERRIDE_FILE="$(mktemp /tmp/gw4j-smoke-override.XXXXXX)"
cat > "$OVERRIDE_FILE" <<'EOF'
services:
  gateway:
    restart: "no"
EOF
log()  { printf '\n\033[1;34m[smoke]\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m[smoke] PASS\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[smoke] NOTE\033[0m %s\n' "$*"; }

# 随机宿主端口（20000~39999），避开本机开发实例与并行冒烟互撞
rand_port() { echo $((20000 + RANDOM % 20000)); }

# 三个服务端口两两不撞（在 write_env 里串起来用）
fresh_port() { # $1..$n = 已占用端口
  local p clash
  while :; do
    p="$(rand_port)"; clash=0
    for occupied in "$@"; do [[ "$p" == "$occupied" ]] && { clash=1; break; }; done
    [[ "$clash" == "0" ]] && { echo "$p"; return 0; }
  done
}

# ------------------------------------------------------------- 临时 .env ----
# 不含任何默认弱口令：全部 openssl 随机生成（JWT secret 64 hex ≥32 字要求）。
write_env() {
  local db_pw jwt_salt jwt_secret open_secret shadow
  local gw_port admin_port pg_port
  gw_port="$(rand_port)"
  admin_port="$(fresh_port "$gw_port")"
  pg_port="$(fresh_port "$gw_port" "$admin_port")"
  db_pw="$(openssl rand -base64 24 | tr '+/' '-_' | tr -d '\n')"
  jwt_secret="$(openssl rand -hex 32)"
  jwt_salt="$(openssl rand -hex 16)"
  open_secret="$(openssl rand -hex 24)"
  shadow="$(openssl rand -hex 16)"
  cat > "$ENV_FILE" <<EOF
PROJECT_GENERATED_BY=deploy-smoke.sh
GATEWAY_HOST_PORT=${gw_port}
ADMIN_HOST_PORT=${admin_port}
POSTGRES_HOST_PORT=${pg_port}
BIND_HOST_IP=127.0.0.1
POSTGRES_DB=gateway4j
POSTGRES_USER=gateway4j
POSTGRES_PASSWORD=${db_pw}
GATEWAY4J_JWT_SECRET=${jwt_secret}
GATEWAY4J_JWT_HASH_SALT=${jwt_salt}
GATEWAY4J_OPEN_API_SECRET=${open_secret}
GATEWAY4J_SHADOW_TOKEN=${shadow}
GATEWAY4J_ENV=default
IMAGE_TAG=smoke
EOF
  chmod 600 "$ENV_FILE"
}

cleanup() {
  if [[ "$KEEP" == "1" ]]; then
    warn "--keep：保留栈与临时 env（${ENV_FILE}）。清理命令："
    echo "  docker compose -p $PROJECT --env-file $ENV_FILE down -v --remove-orphans"
    # override 无密钥（只有 gateway restart:"no"），--keep 也不留，防二次运行 File exists
    rm -f "$OVERRIDE_FILE"
    return 0
  fi
  log "清理栈（docker compose -p $PROJECT down -v --remove-orphans）"
  docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$COMPOSE_FILE" \
    down -v --remove-orphans --timeout 30 >/dev/null 2>&1 || true
  rm -f "$ENV_FILE" "$OVERRIDE_FILE"
}
trap cleanup EXIT

cx() { docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"; }
cxo() { cx -f "$OVERRIDE_FILE" "$@"; }   # order-check 用（gateway restart: "no"）

# 容器健康等待：$1=服务名 $2=超时秒。失败打印该栈全部日志尾部，退出码 2。
wait_healthy() {
  local svc="$1" timeout="$2" waited=0 state
  log "等待 ${svc} healthy（上限 ${timeout}s）..."
  while true; do
    # compose v5 的 ps --format json 是 JSON lines（每容器一行对象）；
    # 不能 jq -s 后 add（对象 add=合并，迭代出的全是字符串值）。
    state="$(cx ps --all --format json 2>/dev/null \
      | jq -rs --arg s "$svc" '[.[]? | select(.Service == $s) | (.Health // "unknown")][0] // "unknown"')"
    if [[ "$state" == "healthy" ]]; then ok "$svc healthy"; return 0; fi
    if (( waited >= timeout )); then
      echo "超时：${svc} 未在 ${timeout}s 内 healthy（最后状态: ${state:-n/a}）" >&2
      cx ps --all || true
      echo "----- 日志尾部（诊断用）-----" >&2
      cx logs --tail 100 admin gateway postgres redis 2>&1 | tail -120 >&2 || true
      return 2
    fi
    sleep 5; waited=$((waited + 5))
  done
}

# order-check：gateway 无表启动 → 必须以非零退出，日志含表不存在/Flyway 类提示。
order_check() {
  # redis 必须在场：它不是被测依赖（admin/Flyway 才是）——缺了它 gateway 会先死在
  # Redis 连接失败上，「表不存在」的部署顺序雷根本轮不到触发（冒烟实测踩过）。
  log "order-check：只起 postgres + redis + gateway（--no-deps 跳过 admin、restart 关闭），验证部署顺序雷"
  cxo up -d --build --no-deps postgres redis
  wait_healthy postgres 60 || exit 3
  wait_healthy redis 60 || exit 3
  cxo up -d --build --no-deps gateway
  local waited=0 exit_code="" deadline=120
  log "等待 gateway 容器退出（上限 ${deadline}s；预期启动期 loadAllConfig 撞「表不存在」快速失败）"
  while (( waited < deadline )); do
    # 同 wait_healthy：JSON lines 直接迭代，不能 add 合并
    exit_code="$(cxo ps --all --format json 2>/dev/null \
      | jq -rs --arg s gateway '[.[]? | select(.Service == $s) | if .State == "exited" then (.ExitCode // 0) else empty end][0] // ""')"
    [[ -n "$exit_code" && "$exit_code" != "0" ]] && break
    sleep 5; waited=$((waited + 5))
  done
  local logs
  logs="$(cxo logs gateway 2>&1 | tail -200 || true)"
  if [[ -z "$exit_code" || "$exit_code" == "0" ]]; then
    if [[ "$exit_code" == "0" ]]; then
      echo "断言失败：gateway 以 0 退出？日志不足以证明顺序雷（退出码 0）" >&2
    else
      echo "断言失败：gateway ${deadline}s 内未退出——当前引擎对空表是延迟报错而非快速失败" >&2
      echo "（这一条与票面『以非零退出』不符，说明 S19-B1 的启动 fail-fast 尚未覆盖此场景）" >&2
    fi
    echo "----- gateway 日志尾部 -----" >&2; echo "$logs" | tail -40 >&2
    return 1
  fi
  if ! grep -Eqi 'relation "[a-z_]+" does not exist|does not exist|Flyway|迁移|migrate|BadSqlGrammar|表不存在' <<<"$logs"; then
    echo "断言失败：gateway 非零退出（exit=${exit_code}）但日志缺少「表不存在 / Flyway / 迁移」类提示" >&2
    echo "----- gateway 日志尾部 -----" >&2; echo "$logs" | tail -40 >&2
    return 1
  fi
  ok "gateway 非零退出（exit=${exit_code}）且日志含表缺失类提示 —— 部署顺序雷成立"
  return 0
}

# ================================================================ 主流程 ====
write_env
# shellcheck disable=SC1090
. "$ENV_FILE"

if [[ "$MODE" == "order-check" ]]; then
  RC=0
  order_check || RC=$?    # set -e 下不能裸调（函数失败会直接退出，拿不到 rc）
  if [[ "$RC" -eq 0 ]]; then echo "ORDER-CHECK OK"; else echo "ORDER-CHECK FAILED (exit=$RC)"; fi
  exit "$RC"
fi

# ---- 1. 起栈（compose 内部按 pg/redis healthy → admin healthy → gateway 顺序）----
log "起栈（docker compose -p $PROJECT up -d --build）..."
cx up -d --build
wait_healthy admin "$WAIT_TIMEOUT_S"   || exit 2
wait_healthy gateway "$WAIT_TIMEOUT_S" || exit 2

ADMIN_URL="http://127.0.0.1:${ADMIN_HOST_PORT}"
GW_URL="http://127.0.0.1:${GATEWAY_HOST_PORT}"

# ---- 2. 登录 admin/admin123（password_stale 记录不视为失败）-----------------
# AuthController#login 返回裸 Map（顶层即 access_token，无 ApiResponse 信封）；
# 与 admin-boot 测试同口径双形态解析（有 code 键=信封取 .data，否则取顶层）。
log "登录 ${ADMIN_URL}/v1/auth/login（admin/admin123）"
LOGIN="$(curl -fsS -X POST "${ADMIN_URL}/v1/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}' )" \
  || { echo "断言失败：登录请求失败（HTTP 非 200 或连接错误）"; exit 1; }
TOKEN="$(jq -er '(if has("code") then .data else . end).access_token // empty' <<<"$LOGIN")" \
  || { echo "断言失败：登录响应缺 access_token（信封与裸形态都未命中，body 头部: $(head -c 300 <<<"$LOGIN")）"; exit 1; }
if jq -e '(if has("code") then .data else . end).password_stale == true' <<<"$LOGIN" >/dev/null; then
  warn "password_stale=true：出厂弱口令提示（记录，不视为失败；生产应立即改密）"
fi
ok "登录成功（token 前 8 位: ${TOKEN:0:8}…）"

# ---- 3. GET /v1/routes 展平 = 7 条种子 --------------------------------------
log "校验种子路由（GET /v1/routes 展平 = 7）"
ROUTES_JSON="$(curl -fsS -H "Authorization: Bearer ${TOKEN}" "${ADMIN_URL}/v1/routes")" \
  || { echo "断言失败：GET /v1/routes 请求失败（admin 未就绪或 token 失效）"; exit 1; }
# 树节点都带 route_type（DISPATCH/BACKEND），展平 = 递归数节点
ROUTE_COUNT="$(jq '[.. | objects | select(has("route_type"))] | length' <<<"$ROUTES_JSON")"
if [[ "$ROUTE_COUNT" != "7" ]]; then
  echo "断言失败：/v1/routes 展平后 $ROUTE_COUNT 条，期望 7 条种子路由" >&2
  echo "body 头部: $(head -c 400 <<<"$ROUTES_JSON")" >&2
  exit 1
fi
ok "种子路由 7 条（api_gateway 分发 + 6 后置）"

# ---- 4. 打网关：错误语义链路 ------------------------------------------------
log "打网关 ${GW_URL}：/api/order/1 期望 502 + code 50200（上游未起）"
R502="$(curl -sS -o /tmp/gw4j-smoke-502.json -w '%{http_code}' "${GW_URL}/api/order/1")" || true
if [[ "$R502" != "502" ]] || [[ "$(jq -r '.code // empty' /tmp/gw4j-smoke-502.json 2>/dev/null)" != "50200" ]]; then
  echo "断言失败：/api/order/1 期望 HTTP 502 + code=50200，实际 HTTP=$R502 body=$(head -c 300 /tmp/gw4j-smoke-502.json 2>/dev/null)" >&2
  exit 1
fi
ok "/api/order/1 → 502 + 50200（上游不可达语义链路通）"

log "打网关：/nothing 期望 404 + code 40400（无匹配路由）"
R404="$(curl -sS -o /tmp/gw4j-smoke-404.json -w '%{http_code}' "${GW_URL}/nothing")" || true
if [[ "$R404" != "404" ]] || [[ "$(jq -r '.code // empty' /tmp/gw4j-smoke-404.json 2>/dev/null)" != "40400" ]]; then
  echo "断言失败：/nothing 期望 HTTP 404 + code=40400，实际 HTTP=$R404 body=$(head -c 300 /tmp/gw4j-smoke-404.json 2>/dev/null)" >&2
  exit 1
fi
ok "/nothing → 404 + 40400（无匹配路由语义通）"

# ---- 5. 大盘 traffic-summary：7 行且全 degraded=false -----------------------
log "校验大盘（GET /v1/monitor/routes/traffic-summary：7 行、degraded 全 false）"
# 上游探测周期 + 指标快照（60s 指纹轮询内的首发装载）需要一点时间；重试 5 次
SUMMARY_OK=0
for i in 1 2 3 4 5; do
  SUM="$(curl -fsS -H "Authorization: Bearer ${TOKEN}" "${ADMIN_URL}/v1/monitor/routes/traffic-summary" 2>/dev/null || echo '{}')"
  ROWS="$(jq '.data | length' <<<"$SUM" 2>/dev/null || echo 0)"
  BAD_DEGRADED="$(jq '[.data[]? | select(.degraded != false)] | length' <<<"$SUM" 2>/dev/null || echo 99)"
  if [[ "$ROWS" == "7" && "$BAD_DEGRADED" == "0" ]]; then SUMMARY_OK=1; break; fi
  warn "第 $i 次尝试：rows=${ROWS:-?} degraded 非 false 行=${BAD_DEGRADED:-?}，5s 后重试"
  sleep 5
done
if [[ "$SUMMARY_OK" != "1" ]]; then
  echo "断言失败：traffic-summary rows=${ROWS}（期望 7）degraded 非 false 行=${BAD_DEGRADED}（期望 0）" >&2
  echo "body 头部: $(head -c 400 <<<"${SUM:-}")" >&2
  exit 1
fi
ok "traffic-summary：7 行且全部 degraded=false"

# ---- 6. 大盘 SSE：8 秒内收到 ≥1 个 metrics 事件 -----------------------------
log "校验大盘 SSE（GET /v1/monitor/stream?token=…，8s 窗口内 ≥1 个 metrics 事件）"
SSE_FILE="$(mktemp /tmp/gw4j-smoke-sse.XXXXXX)"
# curl -m 8 到点自断（exit 28），事件可能已写文件；28 不算失败，看文件内容
curl -sN -m 8 -H 'Accept: text/event-stream' \
     "${ADMIN_URL}/v1/monitor/stream?token=${TOKEN}" -o "$SSE_FILE" || true
# Spring SseEmitter 的 wire 格式是 "event:metrics"（冒号后无空格），两种都认
if ! grep -Eq '^event:[[:space:]]*metrics' "$SSE_FILE"; then
  echo "断言失败：8s 内未收到 metrics 事件，SSE 输出头部:" >&2
  head -c 400 "$SSE_FILE" >&2; echo >&2
  rm -f "$SSE_FILE"
  exit 1
fi
ok "SSE 收到 metrics 事件（事件流头部: $(head -2 "$SSE_FILE" | tr '\n' ' ' | cut -c1-60)…）"
rm -f "$SSE_FILE" /tmp/gw4j-smoke-502.json /tmp/gw4j-smoke-404.json

echo
echo "=============================== SMOKE OK ==============================="
echo "栈已按 --keep 情况处理：KEEP=${KEEP}（0=已清理）项目名 ${PROJECT}"
exit 0
