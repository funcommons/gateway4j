# 业务线 10：网关数据面（data-plane）

- 完成时间：2026-12-21T15:15:38.310Z
- 汇总：12 例 · PASS 12 · FAIL 0 · BLOCKED 0

> 数据面通过 Playwright 发起真实网关流量（9300）并为每条用例用浏览器截图响应；配置由浏览器 UI 登录后经管理面 API 建立（自有 DISPATCH+BACKEND 路由/内置插件），清理后恢复基线。

## 用例结果

| 用例 | 名称 | 结果 | 关键实测 |
|---|---|---|---|
| L10-01 | 管理面隔离：9300 不暴露管理 API | ✅ PASS | 9300 /v1/routes=404 /v1/plugins=404 /v1/users=404（管理 API 不可达） |
| L10-02 | 未匹配路由 404 统一信封 | ✅ PASS | GET /reg21-dp-nomatch-mxxf2b4w → 404 code=40401 message=分发路由无匹配分支 trace_id=8c1e83a2-daa… |
| L10-03 | 基础转发：分发路由 → BACKEND → 本地 echo 后端 | ✅ PASS | dispatch=2135031349356990465/backend=2135031349264715777; publish→ready 1011ms; echo tag=reg21-echo-a path=/reg21-dp/base-mxxf2b4w/hello?x=1 x-echo=reg21 |
| L10-04 | 分发路由：HEADER 条件分流到不同后端 | ✅ PASS | v1→reg21-echo-b(1010ms) v2→reg21-echo-c; 未知 x-ver=v9 → status=404 body={"code":40401,"message":"分发路由无匹配分支","data":null,"success":false,"fail":true,"route_id":"213503136147 |
| L10-05 | Mock 插件：固定响应短路转发 | ✅ PASS | plugin row=2135031369699364866 dispatch=2135031369888108546/backend=2135031369812611074; 200 body={"mock":true,"from":"reg21-dp"} header X-Mock=reg21（1017ms） |
| L10-06 | KeyAuth 插件：无 key 401 / 有 key 200 | ✅ PASS | 无 key→401 body=; header key→200 tag=reg21-echo-a; query key→200 |
| L10-07 | Bypass 动态放行：命中规则跳过 KeyAuth，未命中仍需鉴权 | ✅ PASS | PATCH bypassRules 后：/reg21-dp/auth-mxxf2b4w/health 无 key → 200（1020ms 生效）；/reg21-dp/auth-mxxf2b4w/need 无 key → 401 |
| L10-08 | Rewrite 插件：请求路径改写后转发 | ✅ PASS | 请求 /reg21-dp/rw-mxxf2b4w/target?q=1 → echo path=/rewritten-mxxf2b4w/target?q=1（1006ms 生效） |
| L10-09 | 热更新：下线路由 45s 内摘除，重新发布恢复 | ✅ PASS | 下线(dispatch 2135031398514233346)→404 耗时 528ms；重新发布→200 耗时 526ms |
| L10-10 | 下游不可达：统一错误信封 | ✅ PASS | http=502 code=50200 message=上游不可达 trace_id=5ff9ba9448f1… |
| L10-11 | 批量发布：两条路由发布后数据面生效 | ✅ PASS | bulk-publish 返回={"succeeded":[{"id":"2135031418726584322"},{"id":"2135031418781110273"},{"id":"2135031418835636225"},{"id":"2135031418898550786"}],"failed":[]}；两条路由数据面生效共 1073ms（route1 4ms / route2 1007ms） |
| L10-12 | 版本回滚数据面生效：v1 上游 19101 → v2 19102 → 回滚 v1 回 19101 | ✅ PASS | v1=reg21-echo-a → v2=reg21-echo-b → 回滚到 config_version=1 → reg21-echo-a（1009ms 生效）；版本列表=3:PUBLISH,2:OFFLINE,1:PUBLISH |

## 关键证据

### L10-01 管理面隔离：9300 不暴露管理 API

9300 /v1/routes=404 /v1/plugins=404 /v1/users=404（管理 API 不可达）

![L10-01 L10-01-management-blocked.png](evidence/10-data-plane/L10-01-management-blocked.png)

### L10-02 未匹配路由 404 统一信封

GET /reg21-dp-nomatch-mxxf2b4w → 404 code=40401 message=分发路由无匹配分支 trace_id=8c1e83a2-daa…

![L10-02 L10-02-notfound.png](evidence/10-data-plane/L10-02-notfound.png)

### L10-03 基础转发：分发路由 → BACKEND → 本地 echo 后端

dispatch=2135031349356990465/backend=2135031349264715777; publish→ready 1011ms; echo tag=reg21-echo-a path=/reg21-dp/base-mxxf2b4w/hello?x=1 x-echo=reg21

![L10-03 L10-03-basic-response.png](evidence/10-data-plane/L10-03-basic-response.png)

![L10-03 L10-03-topology-node.png](evidence/10-data-plane/L10-03-topology-node.png)

### L10-04 分发路由：HEADER 条件分流到不同后端

v1→reg21-echo-b(1010ms) v2→reg21-echo-c; 未知 x-ver=v9 → status=404 body={"code":40401,"message":"分发路由无匹配分支","data":null,"success":false,"fail":true,"route_id":"213503136147

![L10-04 L10-04-dispatch-v1.png](evidence/10-data-plane/L10-04-dispatch-v1.png)

![L10-04 L10-04-dispatch-v2.png](evidence/10-data-plane/L10-04-dispatch-v2.png)

### L10-05 Mock 插件：固定响应短路转发

plugin row=2135031369699364866 dispatch=2135031369888108546/backend=2135031369812611074; 200 body={"mock":true,"from":"reg21-dp"} header X-Mock=reg21（1017ms）

![L10-05 L10-05-mock-response.png](evidence/10-data-plane/L10-05-mock-response.png)

### L10-06 KeyAuth 插件：无 key 401 / 有 key 200

无 key→401 body=; header key→200 tag=reg21-echo-a; query key→200

![L10-06 L10-06-auth-no-key.png](evidence/10-data-plane/L10-06-auth-no-key.png)

![L10-06 L10-06-auth-with-key.png](evidence/10-data-plane/L10-06-auth-with-key.png)

### L10-07 Bypass 动态放行：命中规则跳过 KeyAuth，未命中仍需鉴权

PATCH bypassRules 后：/reg21-dp/auth-mxxf2b4w/health 无 key → 200（1020ms 生效）；/reg21-dp/auth-mxxf2b4w/need 无 key → 401

![L10-07 L10-07-bypass-health-no-key.png](evidence/10-data-plane/L10-07-bypass-health-no-key.png)

![L10-07 L10-07-bypass-need-key.png](evidence/10-data-plane/L10-07-bypass-need-key.png)

### L10-08 Rewrite 插件：请求路径改写后转发

请求 /reg21-dp/rw-mxxf2b4w/target?q=1 → echo path=/rewritten-mxxf2b4w/target?q=1（1006ms 生效）

![L10-08 L10-08-rewrite-response.png](evidence/10-data-plane/L10-08-rewrite-response.png)

### L10-09 热更新：下线路由 45s 内摘除，重新发布恢复

下线(dispatch 2135031398514233346)→404 耗时 528ms；重新发布→200 耗时 526ms

![L10-09 L10-09-before-offline.png](evidence/10-data-plane/L10-09-before-offline.png)

![L10-09 L10-09-offline-404.png](evidence/10-data-plane/L10-09-offline-404.png)

![L10-09 L10-09-republished.png](evidence/10-data-plane/L10-09-republished.png)

### L10-10 下游不可达：统一错误信封

http=502 code=50200 message=上游不可达 trace_id=5ff9ba9448f1…

![L10-10 L10-10-unreachable.png](evidence/10-data-plane/L10-10-unreachable.png)

### L10-11 批量发布：两条路由发布后数据面生效

bulk-publish 返回={"succeeded":[{"id":"2135031418726584322"},{"id":"2135031418781110273"},{"id":"2135031418835636225"},{"id":"2135031418898550786"}],"failed":[]}；两条路由数据面生效共 1073ms（route1 4ms / route2 1007ms）

![L10-11 L10-11-bulk-route1.png](evidence/10-data-plane/L10-11-bulk-route1.png)

![L10-11 L10-11-bulk-route2.png](evidence/10-data-plane/L10-11-bulk-route2.png)

### L10-12 版本回滚数据面生效：v1 上游 19101 → v2 19102 → 回滚 v1 回 19101

v1=reg21-echo-a → v2=reg21-echo-b → 回滚到 config_version=1 → reg21-echo-a（1009ms 生效）；版本列表=3:PUBLISH,2:OFFLINE,1:PUBLISH

![L10-12 L10-12-before-rollback-v2.png](evidence/10-data-plane/L10-12-before-rollback-v2.png)

![L10-12 L10-12-after-rollback-v1.png](evidence/10-data-plane/L10-12-after-rollback-v1.png)

## 环境观察与清理

- 环境观察（非本次用例失败）：开发库存在用户创建的根级通配分发路由 `*`（id=2133463966228357122，sort_order=0，path=/**，PUBLISHED，条件仅 /baidu 与 /sina）。它会被 SCG 优先匹配，导致顶层 BACKEND 路由（sort_order=1、path 更具体）被根分发截获并返回 40401「分发路由无匹配分支」；现有 e2e-gateway 套件顶层 BACKEND 路由在此环境下同样受影响。本线用例统一创建自有 DISPATCH 父路由（路径比 /** 更具体）+ BACKEND 子路由对，数据面全部通过。建议在产品侧对 catch-all 分发路由给出风险提示/优先级可视化，并明确 sort_order 与路径特异性的匹配优先级。
- 浏览器 console 记录 6 条 Failed to load resource（404×3、401×2、502×1）：均为截图证据主动用浏览器打开网关错误响应（预期 404/401/502）所致，非前端应用错误；appFailedResponses=0、pageErrors=0。
- 测试数据清理：全部自有 reg21_dp_ 前缀路由/插件经 psql sweep 物理删除（DELETE 绑定 3、版本 47、路由 21、插件 3），三个本地 echo 后端（19101-19103）已停止；终态 DB routes active=15、plugins active=9、bindings active=10、conditions=12、route_version=0、predicates active=1、filters active=4、种子草稿仍 3、gw_ui_layout route-topology v5 md5 未变。
- 数据面热更新实测：发布→数据面生效约 1.0s（Redis pub/sub 即时推送）；下线→404 528ms；重新发布→200 526ms；批量发布 4 条路由→数据面生效共 1073ms；版本回滚→流量切回 v1 上游 1009ms。
- L10-06 KeyAuth 无 key 401 响应体为空（无统一 JSON 错误信封）；若产品要求所有错误出口统一信封，可作为改进项（本次按插件既有语义判定通过，未计为失败）。
