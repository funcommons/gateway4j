# BL-F1 R2 观察记录（数据面，零登录）

## 流量台账
数据面请求共 41 发：矩阵 28 + 信封补拍 5 + 插件链 2 + Host 变体 3 + 方法探针 2 + actuator/health 1。
零登录、零写库、零配置变更；Redis/日志只读。全程无 Config reload（基线 18:46 加载后未变）。

## 502 时延表现（上游全死：8081/8082/8084 无监听）
- 连接拒绝 fast-fail：50200 全部落在 8~18ms（curl 客户端总耗时，含矩阵与信封补拍）。
- 无重试风暴：每次失败转发日志恰好 1 条连接拒绝，无多连尝试。
- gateway4j:upstream:health 新增主动健康探测（-301/-302 reachable=false, latency_ms=1），
  checked_at 与探测流量同窗口——502 前上游状态已被后台探针掌握（新增机制，上轮报告未出现）。

## 日志噪音增量
- 每次失败转发固定 3 条 WARN（FailSafePluginChainRunner：metrics / tracing / logging
  「failed after chain progressed, propagating: Connection refused」）+ 1 条
  UpstreamErrorMappingFilter INFO/WARN——失败可见性良好但同一异常穿透每层插件都打一条，
  链上插件越多噪音线性放大（上轮噪音 #3 的 SERVICE Skip WARN 已消失，现 Skip=0）。
- 全日志 ERROR 仅 1 条（启动期 netty macOS DNS fallback，与业务无关）。

## 新现象候选
1. 【无 host 分发路由全入口失联】默认 Host（localhost:9300）下 7 条路径全部 40400 无路由；
   localhost（无端口）/ 127.0.0.1 / 机器名 zhujiatiandemacbook-pro.local:9300 三种 Host 变体同样 404。
   上轮同探针 /api/user/list 至少匹配 -201（40401）→ 本轮完全无 SCG 入口。
   种子 -201/-202/-204 均为 PUBLISHED 且无 host，现仅能经两个域名根（-100/-101）进入。
   机制假设：SCG 注册时子路由继承根 DOMAIN 的 host（D-05 修复的落地方式），无 host ≠ 通配。
2. 【Method 谓词不拦转发】PUT /api/order/list（api.example.com）→ 50200 且照连 8082，
   route_id=-100（GET 时同路径 50200 route_id=-202）。-202 的 Method=GET,POST 谓词
   只把 SCG 入口归因从 -202 翻到 -100，未阻止转发——方法约束对数据面无实际拦截力。
3. 【metrics field host 段与请求 Host 无关】field = 路由路径模式#zhujiatiandemacbook-pro.local:9300
   （网关本机地址）；请求 Host=api.example.com 的流量也计入同一 field。
   多域名流量按 host 区分不可行（读侧归一问题叠加，衔接 BL-E）。
4. 【UpstreamErrorMappingFilter 新出场】失败转发终审日志来自
   f.c.g.e.f.UpstreamErrorMappingFilter（「Upstream unreachable for route -201 uri http://api.example.com/...」），
   上轮报告未见该类名；log uri 显示的是原始请求 URI（host=请求 Host），实际连接目标是上游地址。

## 归因所需机制假设（待 BL-F2 / 读码终审）
- 信封 route_id = SCG 命中入口路由 id：GET /api/order/list → -202（路径更特异）；
  PUT → -100（-202 被 Method 谓词排除）；wild /demo/anything → -204（/demo/** 比 /** 特异）。
- D-04 语义现况：分发分支条件按原始路径求值（日志「Dispatch route -100 condition /api/pay=/api/pay matched」），
  StripPrefix 在转发段才改写（PRE 见 path=/user/list）——顺序契约已换位。
