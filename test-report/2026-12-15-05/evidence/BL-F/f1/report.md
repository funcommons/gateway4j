# BL-F1 R2 网关数据面·零登录探针（2026-12-15，HEAD 54c93e0）

## 结论
**观测口径：D-04/D-05 在行为上均翻面**——user 链在 api.example.com 入口活了（40401→50200，分支先求值、
StripPrefix 后改写）；evil.com 全封死（上轮照样转发→本轮 40400）；/demo/** 链经 *.demo.example.com 活了
（40401→50200）。但代价是：**无 host 分发路由失去一切非域名入口**（默认 Host 全部 40400，上轮至少 40401），
且 **-202 的 Method 谓词不拦转发**（PUT 照连 8082，仅改信封归因）。两条【新现象候选】需 BL-F2/读码终审。
信封四态（50200/40400/40401/50202）全部合规：X-Trace-Id==body.trace_id、success=false/fail=true。
全矩阵 28 格 + 方法探针 2 + Host 变体 3 全取证；零登录零写库零配置变更，总流量 41 发。

## 匹配矩阵（2 host 域 + 默认 + evil × 7 path，28 格）
| Host \ path | /api/user/list | /api/order/list | /api/product/list | /api/pay/submit | /static/app.css | /demo/anything | /e2e/__none__ |
|---|---|---|---|---|---|---|---|
| 默认 localhost:9300 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 |
| api.example.com | **502/50200 r=-201** | **502/50200 r=-202** | 404/40401 r=-100 | **502/50202 r=-100** | 404/40401 r=-100 | 404/40401 r=-100 | 404/40401 r=-100 |
| *.demo.example.com | 404/40401 r=-101 | 404/40401 r=-101 | 404/40401 r=-101 | 404/40401 r=-101 | 404/40401 r=-101 | **502/50200 r=-204** | 404/40401 r=-101 |
| evil.com | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 |
（格式：HTTP/code；r=信封 route_id；加粗=转发已发生。证据 01-matrix/ 28 文件 + 01-matrix.json）

## 逐格归因（对照 06-seed-config）
- 默认 Host 全 40400「无匹配路由」：种子 7 条 PUBLISHED 中唯一入口是两个 DOMAIN 根（-100 api.example.com、
  -101 *.demo.example.com）；-201/-202/-204（无 host）不再注册为可命中的 SCG 入口【新现象候选 1】。
  Host 变体 localhost / 127.0.0.1 / 机器名同 404，排除「Host 谓词带端口」类解释。
- api.example.com 行：-100（host+/**）命中 → 分支按原始路径求值（日志「condition /api/pay=/api/pay matched」）：
  user→-201→user_service(8081 死) 50200；order→-202→8082 死 50200；pay→-203 DRAFT→50202
  「分支目标未注册：/api/pay/**」（与 ADR-015 语义一致）；其余路径无分支→40401。上轮 40401 的 user 链复活，
  且 PRE 日志见 path=/user/list——StripPrefix=1（gw_route_filter 表）在转发段生效【D-04 观测面已翻面】。
- *.demo.example.com 行：-101 命中 → 分支 CONTAINS /demo → 嵌套 -204 → 8082 死 50200（route=-204）；
  其余路径无分支 40401。上轮「-100 /** 抢入口致 /demo 全灭」不再发生【D-05 遮蔽已消失】。
- evil.com 全 40400：不再继承/泄漏进任何链（上轮 Host: evil.com 的 /api/order/list 照转发）【D-05 不继承已消失】。

## 方法探针（补充矩阵）
- POST /api/order/list（api.example.com）→ 50200 r=-202（-202 谓词 Method=GET,POST 放行）。
- PUT 同路径 → 50200 r=-100 且日志照连 8082——Method 谓词未拦截转发，仅把 SCG 入口归因翻到 -100
  【新现象候选 2】。GET vs PUT 的 route_id 翻面是「子路由继承根 host + 路径特异性入口」假设的关键证据。

## 信封完整性（02/03/04 目录实拍）
| code | 实拍 | X-Trace-Id==trace_id | success/fail | message | route 字段 |
|---|---|---|---|---|---|
| 50200 | 02/50200-user.txt、02/50200-order.txt | ✓ | false/true | 上游不可达 | route_id=-201/-202 |
| 40400 | 03/40400-none.txt | ✓ | false/true | 无匹配路由 | 无 route_id |
| 40401 | 03/40401-product.txt | ✓ | false/true | 分发路由无匹配分支 | route_id=-100 |
| 50202 | 04/50202-pay.txt | ✓ | false/true | 分支目标未注册：/api/pay/** | route_id=-100, target_route=/api/pay/** |
50202 的 target_route 仍显示 RULE 节点 route_name（路径串）而非服务名（上轮观察 #5 依旧）。

## 插件链执行（05-chain/，tracing/logging/metrics 三插件 ENABLED）
- 完整段（req1，api.example.com /api/user/list，L1491-1496）：
  LoggingPlugin [PRE] path=/user/list → forward 连拒 8081 → 3 条 FailSafe WARN（metrics/tracing/logging
  逐层穿透）→ LoggingPlugin [POST] status=200 OK（缺省态，最终 502 由 UpstreamErrorMappingFilter 定写）
  → UpstreamErrorMappingFilter「route -201 … responding 502 (50200)」。
- Redis HASH gateway4j:metrics:routes：3 个 field 全部路由模式（/api/user/**#…、/api/order/**#…、
  /demo/**#…），流量命中后 total/errors/errors_5xx 同步 +1，与 BL-E「field 已变路由模式」一致；
  host 段=网关本机地址（zhujiatiandemacbook-pro.local:9300），与请求 Host 无关【新现象候选 3】。
- 新增 gateway4j:upstream:health HASH：-301/-302 reachable=false（后台主动探测，新增机制）。

## 种子配置对照（06-seed-*.json，psql 只读导出）
- 活路由 10（published=7）：DOMAIN -100 api.example.com+/**、-101 *.demo.example.com+/**；
  RULE -201 /api/user/**、-202 /api/order/**（谓词 Method=GET,POST）、-203 /api/pay/**（DRAFT）、
  -204 /demo/**；SERVICE -301 8081、-302 8082（PUBLISHED）、-303 8084、-304 8085（DRAFT）。
- 条件 8 条：-100→-201/-202/-203（priority 1/2/3）、-101→-204、-201→-301、-202→-302、-204→-302、
  -203→-303；全部 PATH CONTAINS，key 与 value 双填（日志按 key=value 显示）。
- 与上轮差异：SCG 过滤器/谓词从嵌入配置迁出为独立表 gw_route_filter（1 行：-201 StripPrefix=1）/
  gw_route_predicate（1 行：-202 Method=GET,POST）——D-04 修复落点可见。
- 引擎装载基线（Config loaded，18:46，本轮全程无 reload）：routes=10(published=7) conditions=8
  plugins=9 bindings=10 sharedChain=3 routePredicates=1 routeFilters=1。
  bindings=10（9 共享 + id10 rate-limiter 绑 -201）；rate-limiter 定义 DISABLED，本轮无限流行为可观察。

## 终审建议移交
D-04/D-05 的「是否修复」终审留 BL-F2（生命周期实验）与汇编：观测面翻面证据已齐；
但【新现象候选 1】（无 host 路由全入口失联，影响默认 Host 下全部种子链）与【候选 2】（Method 谓词无拦截力）
若被定性为缺陷，D-04/D-05 属「修复引入新回归」而非纯修复。

## 环境备注
栈 9301/9300/9302 未动（9302 未触碰）；上游 8081/8082/8084/8085 全无监听（lsof 证实）→ 所有 502 为连拒
fast-fail（8~18ms）；日志只读切点 L1450；Redis 只读（metrics hlen 3、upstream:health、config:sync）；
全部 41 发流量均为数据面 GET/POST/PUT + 1 次 actuator/health，零登录零 token 零写库零配置变更。
探针脚本 run_matrix.py 留存于本目录；日志摘录 05-chain/log-tail-after-2req.txt、req1-segment.txt。

## 并发干扰核查（重要）
探针窗口 19:28:57–19:32:05 内网关日志零 Config reload（窗口 awk 核查；最后一次基线装载 18:46:13），
矩阵/信封/方法探针全部跑在稳定 10 路由基线上。BL-F2 生命周期实验 19:33:20 才开始建路由
（e2e_blf2_d/db PUBLISHED，19:33:43 装载 routes=12/routeFilters=2，metrics 出现 /e2e/blf2/** field）
——该 field 与 routes=12 均为 BL-F2 所致，不计入本轮归因。gw_route 全表 12 行中 is_deleted=1 的
历史行是其他 BL 早已清理的 E2E 残留（11:33 UTC 前），不在活配置内。
