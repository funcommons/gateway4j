# BL-F1 R3 网关数据面·零登录观察探针（2026-12-15，HEAD 46828e1）

## 结论
**20 格矩阵 20/20 与 R2-F1 逐格【同构】**：默认 Host 全 40400（子路由继承父 host 的 D-05 设计语义不变）、
api.example.com 入口 user/order 链活（50200 r=-201/-202）、a.demo.example.com 通配真实命中 /demo 链
（50200 r=-204）、evil.com 封死全 40400。信封四态（50200/40400/40401/50202）全部合规，无形态漂移。
插件链日志段与 Redis metrics field 形态均与 R2 同构（field 全路由模板模式 + host 段=网关本机地址；
本轮 HLEN 0→3 为本 agent 流量重建，计数与 28 发流量精确对账）。46828e1 对 RouteTrafficSummaryService 的
改动在数据面观感上零回归（BL-E 仍是 N2 终审归属）。
D-05 快照：种子唯一独立 BACKEND -304 search_service 为 **DRAFT 且 path=NULL**（未注册 SCG），种子级
「截胡 vs 让位」探针**不可执行**（需发布=写操作，禁）；仅证 /** 捕全仍在（apihost 任意非分支路径 40401 r=-100）。
R2-F2② 的 DISPATCH-vs-BACKEND 类型序未动结论维持现状，待产品裁决不变。
零登录零写库零配置变更零清理项；总流量 28 发（全部 GET 打 9300，未触碰 9302）。

## 匹配矩阵（4 host × 5 path = 20 格，对照 R2-F1 28 格矩阵的交集列）
| Host \ path | /api/user/list | /api/order/list | /static/app.css | /demo/anything | /e2e/__none__ |
|---|---|---|---|---|---|
| 默认 localhost:9300 | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 |
| api.example.com | **502/50200 r=-201** | **502/50200 r=-202** | 404/40401 r=-100 | 404/40401 r=-100 | 404/40401 r=-100 |
| a.demo.example.com | 404/40401 r=-101 | 404/40401 r=-101 | 404/40401 r=-101 | **502/50200 r=-204** | 404/40401 r=-101 |
| evil.com | 404/40400 | 404/40400 | 404/40400 | 404/40400 | 404/40400 |
（格式：HTTP/code；加粗=转发已发生。证据 01-matrix/ 20 文件 + summary.txt）
逐格对照 R2-F1（R2 列集多 /api/product/list、/api/pay/submit 两条，本轮按任务口径收 5 条）：
**20/20【同构】**，无一格【变化】。R2 三行结论全部复现：默认 Host 全 40400（-201/-202/-204 继承
父域名 host 挡在入口外，BL-F3 已定案【设计语义】）；域名入口归因精确（r=-201/-202/-204/-100/-101）；
evil.com 全封死不泄漏进任何链。a.demo.example.com 三级域名真实命中通配（R2-F3 曾单证，本轮入矩阵复现）。

## 信封完整性（02-envelope/ 实拍，各 1 发）
| code | 实拍 | HTTP | X-Trace-Id==trace_id | success/fail | message | 附加字段 |
|---|---|---|---|---|---|---|
| 50200 | 50200-user.txt | 502 | ✓ | false/true | 上游不可达 | route_id=-201 |
| 40400 | 40400-none.txt | 404 | ✓ | false/true | 无匹配路由 | 无 route_id |
| 40401 | 40401-product.txt | 404 | ✓ | false/true | 分发路由无匹配分支 | route_id=-100 |
| 50202 | 50202-pay.txt | 502 | ✓ | false/true | 分支目标未注册：/api/pay/** | route_id=-100, target_route=/api/pay/** |
【同构】与 R2-F1 四态完全一致。两处 R2 既有观察依旧（非本轮新现）：50202 的 target_route 仍为 RULE
节点 route_name（路径串 /api/pay/**）而非服务名；50200 的 trace_id 为无横线 32 hex（对照 R2 证据
02/50200-user.txt 同为无横线），其余三态为带横线 UUID——两形态并存系 UpstreamErrorMappingFilter 与
通用信封的 trace 源不同，R2 已如此，未漂移。

## 插件链与指标（03-chain/）
- 2 发链路探针（apihost /api/user/list、a.demo /demo/anything）：日志段 req-segment.txt 逐行与 R2-F1
  L1491-1496【同构】——LoggingPlugin [PRE] method/path → 连拒 8081/8082 → 3 条 FailSafe WARN
  （metrics/tracing/logging 逐层穿透）→ LoggingPlugin [POST] status=200 OK（缺省态）→
  UpstreamErrorMappingFilter「Upstream unreachable for route -201/-204 … responding 502 (50200)」。
  StripPrefix 观察点同构：-201 链 PRE 见 path=/user/list（去头），-204 链见 path=/demo/anything（无改写）。
- Redis HASH gateway4j:metrics:routes：本轮开测前 HLEN=0（栈 46828e1 重建后清空，R2 残留 field 已不在），
  我的流量后 HLEN=3，field 全路由模板模式【同构】：/api/user/**、/api/order/**、/demo/** 各带 host 段
  zhujiatiandemacbook-pro.local:9300（=网关本机地址，与请求 Host 无关，R2 观察不变）。
  计数与流量精确对账：user total=3（矩阵1+信封1+链1）、order total=1、demo total=2，errors=total
  （全 502）；50202 那发（/api/pay/submit）未产生 field——转发未发生不计入，语义正确。
- gateway4j:upstream:health：-301/-302 reachable=false（checked_at 为本轮窗口，后台探测在跑）；
  另有 8 条 R2-F2/F3 实验路由的雪花 id 残留 field（checked_at 停在 R2 时段，跨网关重启未清）——
  health HASH 对已删路由无清理机制，遗留观察（非本轮新现、量小不碍事，建议 someday 清理）。

## D-05 遮蔽现状快照（04-d05/）
- psql 前置核查（05-seed/routes-live.txt）：活路由 10 里**唯一**无 host 的独立 BACKEND = -304
  search_service（upstream http://localhost:8085），且 status=**DRAFT**、path=**NULL**、parent=NULL。
  其余 BACKEND 均挂在分发树上（-301←-201、-302←-202、-303←-203 DRAFT）。
- 因 DRAFT 不注册 SCG（config loaded published=7 佐证；BL-F2 实验 4 已证 DRAFT 不装载）且 path 为空
  无「自己的路径」可打——**种子级「截胡 vs 让位」探针不可执行**，定性为证据缺口而非行为结论。
- 可观测代理（如实标注非诊断）：Host: api.example.com × /search/anything → 404/40401 route_id=-100
  —— /** 捕全仍在并吸收全部域内非分支路径；默认 Host 同路径 → 404/40400（无 SCG 路由命中）。
  这两发只能证 catch-all 存活，**不能**判「-304 若发布是否让位」。
- 现状定谳依据仍是 R2-F2 实验 2a + R2-F3 读码：SCG order 层 DISPATCH 恒先于 BACKEND（类型序未动），
  host+/** 捕全对独立 BACKEND 的遮蔽保留——本轮无写操作无法重演，维持「未修·待产品裁决」结论不变。

## 种子配置存档（05-seed/，psql 只读）
- gw_route 10 行（published 7）：-100 api.example.com+/**、-101 *.demo.example.com+/**（DOMAIN 根）；
  DISPATCH -201 /api/user/**←-100、-202 /api/order/**←-100、-203 /api/pay/**←-100（DRAFT）、
  -204 /demo/**←-101；BACKEND -301(8081)、-302(8082)、-303(8084,DRAFT)、-304(8085,DRAFT,无host无path)。
- gw_route_condition 8 行（id 1-8 与 R2 逐条同）：-100→-201/-202/-203（priority 1/2/3）、-101→-204、
  -201→-301、-202→-302、-204→-302、-203→-303；全 PATH CONTAINS，key/value 双填。
- gw_route_predicate 1 行（-202 Method=GET,POST）；gw_route_filter 1 行（-201 StripPrefix=1）；
  plugins 9（ENABLED 3）/ bindings 10——五件套与 R2 基线完全一致，种子零漂移。

## 环境备注（流量发数与干扰核查）
- 栈：9301 admin PID 47522 / 9300 gateway PID 47629（与线报一致，勿动未动）；9302 零触碰。
  网关为 46828e1 重建实例（22:27:02 启动，日志轮转 .before-46828e1），启动装载 routes=10 (published=7)
  conditions=8 plugins=9 bindings=10 sharedChain=3 routePredicates=1 routeFilters=1——与库逐项一致。
- 本 agent 总流量 **28 发**，全 GET 打 9300 数据面：矩阵 20 + 信封 4 + 链路 2 + D-05 2。
  零登录零 token、零写库（psql 全程只读）、零配置变更、Redis 只读、网关/admin 日志只读；无清理项。
- 并发干扰核查：窗口内网关 Config loaded 计数=1（仅启动装载），零 reload/零推送事件——全部探针跑在
  稳定基线上；admin 日志无 429/无 10500（grep 命中的 1 行系 trace id 子串「…83a7429539f」假阳性，
  该行实为并行 UI 会话的 RefreshToken 撤销日志）。metrics HASH 三 field 计数与本人流量精确对账，
  亦证窗口内无他方流量混入种子链路。
- 上游 8081/8082 依旧无监听（连拒 fast-fail 4~5ms，与 R2 口径一致）；8084/8085 同死但本轮仅经 DRAFT
  路由引用，未实测。N2（RouteTrafficSummaryService 改动）终审归 BL-E；本轮数据面侧旁证：metrics
  field 形态/计数口径无漂移。
- 探针产物：01-matrix/（20 格 + summary.txt）、02-envelope/（4 实拍）、03-chain/（req-segment.txt、
  cutpoint.txt、metrics-fields.txt）、04-d05/（2 实拍）、05-seed/（routes/conditions 两次导出）。

## 遗留与移交
- 证据缺口（非缺陷）：种子独立 BACKEND -304 DRAFT+无 path，D-05④ 遮蔽是否让位在种子上不可观测；
  若产品要验，需一条发布态独立 BACKEND（写操作，另行立项）。
- R2 遗留全部原样保留：50202 target_route 显示路径串；50200 trace 无横线形态；upstream:health 对已删
  路由的残留 field 无清理；均非本轮新现、无恶化。
