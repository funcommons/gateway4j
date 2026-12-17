# BL-F1 R4 网关数据面·零登录观察探针（2026-12-16，HEAD 019da6e）

## 结论
**12 格矩阵 12/12 与 R3-F1 逐格【同构】（0 格变化）**；信封 50200/40400 两态合规【同构】。
**health 残留清理【生效】（主点）**：R3 见证 10 field（-301/-302 + 8 条已删路由雪花 id 残留）→ 本轮
before 快照起 HLEN 恒 =2、field 集恒 ={-301,-302}，与 PUBLISHED BACKEND 集精确一致，跨 2+ 探测周期
稳定、checked_at 逐周期推进（10:49:06→10:52:06→10:53:06）。机制（只读源码）：019da6e 在
UpstreamHealthProbe.probeAll（每 30s fixedDelay，initialDelay 15s）新增 pruneStaleFields（清非
PUBLISHED BACKEND field）+ evictRoute（接线 RouteController.deleteRoute:307）。归因注记：本轮
admin 停机窗口 ≈45s（旧 10:32:01 关停→新 10:32:46 起停）< TTL 90s，key 大概率未过期 → 残留应为
重启后首轮 prune（≈10:33:05）清掉（高置信推断，旧进程末次写时间无法回溯取证）；「prune 逐 field
删除」动作本身因只读纪律未能注入假 field 实演，以末态+代码读码+周期稳定为证（证据缺口如实标注）。
D-05 现状【维持待裁决】：-304 仍 DRAFT+path=NULL，种子级探针依旧不可执行（本轮零写库）。
总流量 **14 发**（全 GET 打 9300）；窗口外观测到 1 发外来流量（10:34:23 路由 -202，他人所致，
metrics 对账分账记录）。零登录零写库零配置变更零清理项。

## 匹配矩阵（4 host × 3 path = 12 格，证据 01-matrix/ 12 文件 + summary.txt）
| Host \ path | /api/order/list | /api/user/list | /demo/anything |
|---|---|---|---|
| 默认 localhost:9300 | 404/40400 | 404/40400 | 404/40400 |
| api.example.com | **502/50200 r=-202** | **502/50200 r=-201** | 404/40401 r=-100 |
| a.demo.example.com | 404/40401 r=-101 | 404/40401 r=-101 | **502/50200 r=-204** |
| evil.com | 404/40400 | 404/40400 | 404/40400 |
（格式 HTTP/code；加粗=转发已发生。route_id 为响应体字段实拍，- = 无该字段）
逐格对照 R3-F1 20 格矩阵同列：**12/12【同构】**。三行结论全部复现：默认 Host 全 40400（继承父域名
host 挡在入口外，D-05 设计语义不变）；域名入口归因精确（r=-201/-202/-204/-100/-101 与 R3 全同）；
evil.com 全封死；a.demo.example.com 通配真实命中 /demo 链。success=false/fail=true 12 格全有。
插件链日志段抽查（10:51:50 前后）与 R3 同构：LoggingPlugin [PRE] → 连拒 8081/8082 → FailSafe WARN
（metrics/tracing/logging 逐层穿透）→ LoggingPlugin [POST] status=200 OK（缺省态）→
UpstreamErrorMappingFilter「Upstream unreachable for route -201/-202/-204 … responding 502」；
-201 链 StripPrefix 观察点同构（PRE 见 path=/user/list 去头）。

## 信封抽查（02-envelope/ 实拍，各 1 发）
| code | 实拍 | HTTP | X-Trace-Id==trace_id | success/fail | route_id | trace 形态 |
|---|---|---|---|---|---|---|
| 50200 | 50200-user.txt | 502 | ✓ | false/true | "-201" | 无横线 32 hex（UpstreamErrorMappingFilter 源） |
| 40400 | 40400-none.txt | 404 | ✓ | false/true | 无 | 带横线 UUID（通用信封源） |
【同构】与 R3 两态一致；50200 无横线 / 40400 带横线的双形态并存亦未漂移（R2 既有观察，非本轮新现）。

## health 残留清理专节（03-health/，主点）
探测周期（源码只读）：UpstreamHealthProbe 在 admin-boot 进程内 @Scheduled(fixedDelay=30_000,
initialDelay=15_000)；写 HASH 后 expire 90s（key 级，写即续期）；每轮末 pruneStaleFields。
| 时点 | 时刻 | HLEN | field 集 | TTL | checked_at（epoch ms → 当地） |
|---|---|---|---|---|---|
| before | 10:49:51 取 | 2 | {-301,-302} | 71 | 1797389346024 → 10:49:06 |
| mid | 10:52:27 取 | 2 | {-301,-302} | 69 | 1797389526148 → 10:52:06 |
| after | 10:53:13 取 | 2 | {-301,-302} | 82 | 1797389586218 → 10:53:06 |
（三份 HGETALL 实拍全存 03-health/before|mid|after-hgetall.txt；reachable=false、latency 1-4ms
——8081/8082 死上游口径与 R2/R3 一致）
- a) 重启后残留：**已不在**。R3 时段 HASH=10 field（2 活 + 8 条 R2-F2/F3 实验路由雪花 id，
  checked_at 停在 R2 时段跨重启不清）；本轮三轮快照均恒 2 field，8 条残留全消失。
- b) 收敛性：field 集 = PUBLISHED BACKEND 集（psql 实拍恰 -301/-302 两条 PUBLISHED BACKEND），
  跨 ≥2 探测周期稳定且 checked_at 逐周期推进（探测在跑、无僵尸）。
- c) 结论【清理生效】。机制上本轮栈为 019da6e 构建（10:32:46 admin / 10:33:05 gateway 重启），
  首个探测周期 ≈10:33:05 即应执行 prune；admin 停机 ≈45s < TTL 90s，key 大概率未过期——残留
  是 prune 清掉的而非 TTL 过期重造（高置信推断，无法回溯旧进程末次写时间精确证真）。
- 边界如实标注：①prune 的「逐 field 删除」动作未实演（只读纪律禁注入假 field），以末态收敛 +
  源码读码 + 三轮稳定为证；②admin 日志零探测异常（grep 清理/探测 WARN 无命中，prune 静默运行）；
  ③evictRoute（删路由即清）本轮零删路由无法触发，仅源码确认接线（RouteController.java:307）。

## 种子配置存档（04-seed/routes-live.txt，psql 只读）
gw_route 活行 10（PUBLISHED 7），与 R3 基线零漂移：
- DOMAIN 根：-100 api.example.com+/**、-101 *.demo.example.com+/**（均 PUBLISHED）
- DISPATCH：-201 /api/user/**←-100、-202 /api/order/**←-100、-204 /demo/**←-101（PUBLISHED）、
  -203 /api/pay/**←-100（DRAFT）
- BACKEND：-301 user_service(8081, PUBLISHED, parent=-201)、-302 order_service(8082, PUBLISHED,
  parent=-202)、-303 payment_service(8084, DRAFT, parent=-203)、-304 search_service(8085, **DRAFT,
  host=NULL, path=NULL**, parent=-)
- D-05 快照：唯一无 host 独立 BACKEND -304 仍 DRAFT+无 path → 种子级「截胡 vs 让位」探针依旧
  不可执行（需发布=写操作，禁）。维持 R3/R2 结论「host+/** 捕全对独立 BACKEND 遮蔽保留·待产品裁决」，
  本轮为 R3-F1 矩阵同构结论的又一次独立复现，状态不变。

## 环境备注（流量发数与干扰核查）
- 栈：9301 admin PID 58956（10:32:46 起，019da6e 构建）/ 9300 gateway PID 59071（10:33:05 起）；
  与线报一致勿动未动；9302 零触碰。
- 本 agent 总流量 **14 发**，全 GET 打 9300：矩阵 12 + 信封 2。零登录零 token、零写库（psql 全程
  只读 SELECT）、零配置变更、Redis 全程只读（HGETALL/HKEYS/HLEN/TTL/TYPE）、网关/admin 日志只读。
- 外来流量核查：网关日志全程 5 条「Upstream unreachable」= 我的 4 发（10:51:50 ×3 + 10:52:27 ×1）
  + **1 发外来（10:34:23 路由 -202，早于我窗口，他人/UI 线所致）**。metrics:routes HASH 3 field：
  /api/user/** total=2（全我的）、/demo/** total=1（全我的）、/api/order/** total=2（我的 1 +
  外来 1）——与日志逐发精确对账。field 全路由模板模式 + host 段=zhujiatiandemacbook-pro.local:9300
  （网关本机地址，与请求 Host 无关），与 R3【同构】。
- 网关 Config loaded 计数 = 1（仅 10:33:08 启动装载），窗口内零 reload/零推送——全部探针跑在稳定
  基线上；admin 日志零 429 零探测异常。
- 探测周期与等待：源码注释/注解推断 30s（fixedDelay）+initialDelay 15s、TTL 90s——实测 checked_at
  推进（10:49:06→10:52:06→10:53:06）与 TTL 68~82 波动印证周期在跑，等待窗口 ≈3.5 分钟（before
  10:49:51 → after 10:53:13），≤3 分钟上限内的「等 1-2 周期」以 mid（10:52:27）与 after（10:53:13）
  两点满足。
- 证据目录：01-matrix/（12 格 + summary.txt）、02-envelope/（2 实拍）、03-health/（before/mid/after
  三份 HGETALL）、04-seed/（routes-live.txt）。
