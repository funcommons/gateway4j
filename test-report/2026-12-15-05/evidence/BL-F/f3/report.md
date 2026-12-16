# BL-F3 第二轮：BL-F1 两条新现象候选定案（2026-12-15，HEAD 54c93e0）

环境：9301 admin=91978 / 9300 gateway=92157 / 9302 vite=92179（全程未动）；登录 1 次。
方法：只做因果实验 + 读码，不改任何代码；自建路由 e2e_blf3_ 前缀，收尾全清（见清场节）。

## 结论行
- 候选 1「无 host 分发路由全入口失联」→【设计语义（BL-F1 归因误读，非缺陷非数据问题）】：
  无 host ≠ 不可达。根节点（无 parent）无 host = 引擎不加 Host 谓词 = 匹配所有 Host
  （自建 e2e_blf3_h 实验证实：默认/任意/域名 Host 全通到叶上游）。种子 -201/-202/-204 的失联
  真因是它们是 -100/-101 的子节点，经 D-05 resolveEffectiveHost 继承父域名 host
  （api.example.com / *.demo.example.com），默认 Host 被继承的 Host 谓词正确挡在入口外。
  host 非必填（API 接受 NULL 与 `*`，`*` 归一为「不加谓词=全匹配」）；种子缺 host 列不是数据问题
  ——host 语义由父节点供给。候选表述里的「host 必填/显式通配」不成立。
- 候选 2「Method 谓词不拦转发」→【设计语义】：Method=GET,POST 已注册且在 SCG 入口层真实生效
  （GET/POST → SCG 入口归因 -202；PUT/DELETE → 入口被拒翻到 -100。若谓词失效，PUT 应仍归因 -202）。
  PUT/DELETE 照连 8082 是因为 -100 /** 入口的分支分发只评 gw_route_condition（本链全 PATH CONTAINS），
  分支目标 -202 的准入谓词不在分发层复评。DATABASE_DESIGN §5.15 明文分工：
  gw_route_predicate=路由准入层（AND、SCG 原生）/ gw_route_condition=DISPATCH 分发层（OR、扩展算子），
  两者互不替代；条件层本身支持 METHOD 条件类型（RouteConditionMatcher L61，种子未用）。
- 两条均有「配置脚枪」属性（无 host 根路由隐式全 Host 匹配；分支目标上的 Method 谓词对分支转发
  流量无约束力），但都在文档口径内——建议产品侧考虑 UI 提示，不构成本轮定性缺陷。

## 候选 1：无 host 分发路由全入口失联 → 定案【设计语义】

### 事实（psql 只读种子）
- 活路由 10（published 7）：DOMAIN 根 -100 host=api.example.com path=/**、-101 host=*.demo.example.com
  path=/**；DISPATCH -201 /api/user/**（parent=-100）、-202 /api/order/**（parent=-100）、
  -203 /api/pay/**（parent=-100，DRAFT）、-204 /demo/**（parent=-101）——四条 host 列全 NULL；
  BACKEND -301(8081,parent=-201)、-302(8082,parent=-202)、-303(8084,DRAFT)、-304(8085,DRAFT)。
  即：种子无 host 的分发路由全部挂在带域名的根下，无一例外。
- 观测复核（01-host/obs-*.txt）：默认 Host 打 /api/order/list、/api/user/list、/static/app.css
  → 全 404/40400「无匹配路由」（与 BL-F1 矩阵一致）；
  Host: api.example.com /api/order/list → 502/50200 route_id=-202（链通，上游死）；
  Host: *.demo.example.com /demo/x → 502/50200 route_id=-204（通配串原样发也被 SCG Host 谓词命中）；
  Host: a.demo.example.com /demo/x → 502/50200 route_id=-204（通配真实命中）。

### 因果实验（01-host/）
自建 e2e_blf3_h：DISPATCH **不带 host**、path=/e2e/blf3/**、parent=NULL（根）
  + 条件 PATH CONTAINS /e2e/blf3 → 子 e2e_blf3_hb（BACKEND /e2e/blf3/** → 127.0.0.1:9391 死上游）；
  两级均发布（config loaded routes=12→14 递增可见）。
- 默认 Host（localhost:9300）打 /e2e/blf3/x → **502/50200 route_id=e2e_blf3_h**（probe-nohost-default.txt）
  —— 无 host 根分发路由在默认 Host 下**可达**，分支解析成功、转发到死上游（连拒 9391，日志佐证）。
  「无 host 路由不可达」被直接证伪。
- Host: whatever.test 同路径 → 50200 route_id=e2e_blf3_h（probe-nohost-whateverhost.txt）——任意 Host 都通
  = 无 Host 谓词（匹配所有）。
- Host: api.example.com 同路径 → 50200 route_id=e2e_blf3_h（probe-nohost-apihost.txt）。
- 对照组 e2e_blf3_w：DISPATCH **host=\***（API 接受，create-dispatch-hoststar.json）path=/e2e/blf3w/**
  + 子 e2e_blf3_wb（9391 死）：默认 Host 打 /e2e/blf3w/x → 50200 route_id=e2e_blf3_w；
  Host: api.example.com → 同样 50200 route_id=e2e_blf3_w（probe-hoststar-*.txt）
  —— `*` 显式通配 = 归一为「不加 Host 谓词」，行为与不带 host 完全一致。
- 反证闭环（种子侧，无需再实验）：若 -201 未带任何 Host 谓词，默认 Host 下 GET /api/user/list 应命中
  -201（具体路径 order 胜 -100 的 /** catch-all，BL-F2 已证）；实测 40400 → -201 的 SCG 入口必带
  一个对 localhost 失败的 Host 谓词，而 -201 自身 host=NULL，谓词只能来自父节点继承（BL-F2 实验 2
  已证继承机制）。两侧证据互锁。

### 读码佐证（只读，gateway4j-engine/src/main/java/.../route/locator/DynamicRouteLocator.java）
- L274-288 scgPredicates()：effectiveHost 非空且路由自带谓词里没有显式 Host= 定义时，才
  `definitions.add("Host=" + effectiveHost)`——即 host 语义是通过**追加一条 SCG Host 谓词**实现；
  effectiveHost == null → definitions 里没有 Host= → 该路由 SCG 入口**无 Host 约束 = 匹配所有 Host**。
- L292-315 resolveEffectiveHost()（注释原文「D-05：子节点继承父级 DOMAIN 节点的有效 host
  （非空且非通配 *），防止绕过域名层直达子路由」）：
  自身 host 非空白 → 返回，但 `"*".equals(h) ? null : h`（`*` 归一为 null = 不加谓词）；
  否则沿 parent_route_id 向上找第一个非空白非 `*` 的 host 返回；找不到 → null。
- 结论映射：根无 host（且无父）→ null → 匹配所有（实验 1）；子无 host + 父有 host → 继承
  （种子 -201/-202/-204）；`*` → null → 匹配所有（对照组）。三种情形与三组实验一一对应。

### 定性：三选一 →【设计语义】
- 「产品缺陷（无 host 路由不可达）」不成立：无 host **根**路由可达所有 Host（实验实证）。
- 「种子缺 host 是数据问题」不成立：种子无 host 路由全部是域名根的子节点，host 语义由父供给，
  域名外入口被挡是 D-05 修复的**设计目标本身**（防止绕过域名层直达子路由）；
  上一轮（修复前）默认 Host 能走到 40401 恰是当时的绕洞行为。
- 残留的「部分缺陷」成分也不成立：行为全部落在 SCG「无谓词=全匹配」标准语义 + D-05 设计口径内；
  唯一可改进项是 UI/文档未提示「无 host 根路由 = 全 Host 匹配」的隐式语义（脚枪，非缺陷）。

## 候选 2：Method 谓词不拦转发 → 定案【设计语义】

### 事实（psql 只读）
- gw_route_predicate 活行仅 1 条：id=1, route_id=-202, definition=`Method=GET,POST`, sort_order=0
  ——Method 约束在**路由谓词层**（gw_route_predicate），不在分支条件层；
  gw_route_condition 8 条全是 PATH CONTAINS（-100→-201/-202/-203、-101→-204、叶挂 BACKEND）。
- 引擎装载基线 routePredicates=1（与落库一致）。

### 实验（02-method/，Host: api.example.com，每法一发）
| 方法 | HTTP | 信封 code | route_id | 日志 Upstream unreachable 行 |
|---|---|---|---|---|
| GET | 502 | 50200 | -202 | route -202 → Connection refused 8082 |
| PUT | 502 | 50200 | -100 | route -100 → Connection refused 8082 |
| POST | 502 | 50200 | -202 | route -202 → Connection refused 8082 |
| DELETE | 502 | 50200 | -100 | route -100 → Connection refused 8082 |
（method-GET/PUT/POST/DELETE-apihost.txt；对照 PUT + 默认 Host → 40400，继承 host 挡入口，与候选 1 一致）
- 关键读数：**Method 谓词参与且只在 SCG 入口匹配生效**——GET/POST 命中 -202 的具体路径入口；
  PUT/DELETE 被 -202 入口的 Method 谓词拒绝后落到 -100（/** catch-all）入口。若谓词没注册，
  PUT 应与 GET 同归因 -202（路径更具体、order 更小）——归因翻面即谓词在位且被求值的直接证据。
- 四法全部连到 8082：PUT/DELETE 走 -100 入口 → DispatchRoutingFilter 按 -100 的分支条件
  （PATH CONTAINS /api/order）解析目标 -202 → 转发其链（-302，8082）。转发发生在分发层，
  分发层不复评目标路由的准入谓词。

### 读码佐证（只读）
- 注册：gateway4j-engine/.../route/predicate/ScgRoutePredicateSupport.java L148
  `register(factories, new MethodRoutePredicateFactory())`——Method 谓词经 SCG 原生工厂注册，
  「Method=GET,POST」按 SCG shortcut 语义编译（DATABASE_DESIGN §5.15：与 Path 谓词 AND 组合，
  路由准入语义由构造保证与 SCG 100% 对齐；未知名跳过 fail-open、已知名缺参恒不匹配 fail-closed）。
- 求值位置 1（入口层）：谓词挂在 DynamicRouteLocator 注册的 SCG Route 上，由 SCG
  RoutePredicateHandlerMapping 在入口匹配时求值——实验的归因翻面（GET/POST↔PUT/DELETE）发生在这一层。
- 求值位置 2（分发层）：.../route/dispatcher/RouteDispatcher.java 全文无 predicate 引用
  （grep 证实），分支解析只走 gw_route_condition；.../filter/DispatchRoutingFilter.java 类注释明示
  「resolves the actual target sub-route via RouteDispatcher (HEADER/QUERY/BODY/GROOVY conditions,
  nested dispatch…)」后改写 GATEWAY_REQUEST_URL_ATTR 由标准 SCG routing filter 转发——
  目标子路由的准入谓词不在分发链上求值，**结构性绕过而非谓词失灵**。
- 条件层其实能表达方法约束：.../route/matcher/RouteConditionMatcher.java L61
  `case "METHOD" -> matchMethod(exchange, operator, value)`（L222 实现，EQ 大小写不敏感）；
  DATABASE_DESIGN.md L356 条件字典含 METHOD 类型。种子链没用它，所以 PUT 无条件层可拦点。

### 定性：三选一 →【设计语义】
- 「产品缺陷（Method 谓词失效）」不成立：谓词已注册（routePredicates=1、SCG 工厂在位）且被求值
  （归因翻面是行为证据）；它对「SCG 入口准入」的约束力完整。
- 「误报」不成立：现象真实——PUT/DELETE 确实到达 8082，Method=GET,POST 对 /api/order/**
  不构成方法白名单（只要 -100 /** 入口存在且其分支条件只看 PATH）。
- 落「设计语义」：DATABASE_DESIGN §5.15「与 gw_route_condition 的分工」明文——
  gw_route_predicate=路由准入层（AND、SCG 原生）；gw_route_condition=DISPATCH 分发层（OR、扩展算子），
  **两者互不替代**。Method 谓词只在准入层生效、分支转发只看条件层，是文档口径内的分层结果。
  要在分发链上拦方法，正确姿势是给 -100→-202 的分支加 METHOD 条件（条件层原生支持）。
- 产品侧脚枪提示（非缺陷）：在既是 SCG 入口又是分支目标的路由上配 Method 谓词，其约束力取决于
  请求从哪个入口进来（直接入口被拦、catch-all 分支路径放行）——UI/文档值得提示，
  否则配置者会误以为配了方法白名单。

## 清场核对
- 4 条 e2e_blf3_* 全部 offline → DELETE（cleanup-log.txt；GET 回读 10601「路由未找到」）：
  psql 终态 routes_active=10 / published=7 / e2e_% 活路由=0 / e2e 条件=0 / 孤儿活谓词=0 /
  孤儿活 filter=0 / plugins=9 / bindings_live=10 —— 回到基线。
- 网关末次 Config loaded（19:56:33）：routes=10 (published=7) conditions=8 plugins=9 bindings=10
  sharedChain=3 routePredicates=1 routeFilters=1 —— 与 BL-F1 基线一致。

## 环境备注
- 登录 1 次（POST /v1/auth/login，login-response.json；token 复用至收尾，未再登录）。
- 数据面流量 29 发（观测复核 12 + 候选1实验 10 + 方法探针 5 + 启动 health 2；
  每个「探针」为 -i 与纯 body 两发者已按 2 发计）；管理端 API 18 次
  （create 4 / publish 4 / offline 4 / delete 4 / GET 回读 1 / login 1）。
- 网关日志只读（切点：基线 Config loaded 第 270 行后）；Redis 未触碰；上游 8081/8082/8084/8085
  全无监听（502 全为连拒 fast-fail，与 BL-E 口径一致）；9391 为本轮死上游。
- 零代码改动、零迁移、零种子数据变更；实验产物在 01-host/、02-method/；
  metrics HASH 新增 /e2e/blf3/**、/e2e/blf3w/** 两个模板 field 未删（与 BL-F2 残留口径一致）。
- 探针全程未遇 429/10500；本轮窗口内无其他 BL 并发写（config loaded 行数递增均可对应到本轮
  create/publish/offline 事件）。
