# 复测业务线 10：网关数据面（2026-12-22-01）

- 本轮：12 例 · PASS 12 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：0/0 已修复

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| L10-01 | 管理面隔离：9300 不暴露管理 API | ✅ PASS | 0.4s | 9300 /v1/routes=404 /v1/plugins=404 /v1/users=404（管理 API 不可达） |
| L10-02 | 未匹配路由 404 统一信封 | ✅ PASS | 0.4s | GET /reg21-dp-nomatch-mxy6oekq → 404 code=40401 message=分发路由无匹配分支 trace_id=52a21c40-3a6… |
| L10-03 | 基础转发：分发路由 → BACKEND → 本地 echo 后端 | ✅ PASS | 3.1s | dispatch=2135225884850733057/backend=2135225884766846977; publish→ready 1125ms; echo tag=reg21-echo-a path=/reg21-dp/base-mxy6oekq/hello?x=1 x-echo=reg21 |
| L10-04 | 分发路由：HEADER 条件分流到不同后端 | ✅ PASS | 2.1s | v1→reg21-echo-b(1013ms) v2→reg21-echo-c; 未知 x-ver=v9 → status=404 body={"code":40401,"message":"分发路由无匹配分支","data":null,"success":false,"fail":true,"route_id":"213522589789 |
| L10-05 | Mock 插件：固定响应短路转发 | ✅ PASS | 1.7s | plugin row=2135225906401067009 dispatch=2135225906661113857/backend=2135225906573033474; 200 body={"mock":true,"from":"reg21-dp"} header X-Mock=reg21（1011ms） |
| L10-06 | KeyAuth 插件：无 key 401 / 有 key 200 | ✅ PASS | 2.1s | 无 key→401 body=; header key→200 tag=reg21-echo-a; query key→200 |
| L10-07 | Bypass 动态放行：命中规则跳过 KeyAuth，未命中仍需鉴权 | ✅ PASS | 1.8s | PATCH bypassRules 后：/reg21-dp/auth-mxy6oekq/health 无 key → 200（1021ms 生效）；/reg21-dp/auth-mxy6oekq/need 无 key → 401 |
| L10-08 | Rewrite 插件：请求路径改写后转发 | ✅ PASS | 2.1s | 请求 /reg21-dp/rw-mxy6oekq/target?q=1 → echo path=/rewritten-mxy6oekq/target?q=1（1018ms 生效） |
| L10-09 | 热更新：下线路由 45s 内摘除，重新发布恢复 | ✅ PASS | 3.5s | 下线(dispatch 2135225941050212353)→404 耗时 548ms；重新发布→200 耗时 538ms |
| L10-10 | 下游不可达：统一错误信封 | ✅ PASS | 1.8s | http=502 code=50200 message=上游不可达 trace_id=a1e2a099df47… |
| L10-11 | 批量发布：两条路由发布后数据面生效 | ✅ PASS | 2.4s | bulk-publish 返回={"succeeded":[{"id":"2135225963477155841"},{"id":"2135225963556847617"},{"id":"2135225963632345090"},{"id":"2135225963728814081"}],"failed":[]}；两条路由数据面生效共 1103ms（route1 12ms / route2 1015ms） |
| L10-12 | 版本回滚数据面生效：v1 上游 19101 → v2 19102 → 回滚 v1 回 19101 | ✅ PASS | 4.2s | v1=reg21-echo-a → v2=reg21-echo-b → 回滚到 config_version=1 → reg21-echo-a（1017ms 生效）；版本列表=3:PUBLISH,2:OFFLINE,1:PUBLISH |

## 截图证据（通过=关键图；失败=完整证据）

**L10-01 管理面隔离：9300 不暴露管理 API（PASS）**

![L10-01](evidence/10-data-plane/L10-01-management-blocked.png)

**L10-02 未匹配路由 404 统一信封（PASS）**

![L10-02](evidence/10-data-plane/L10-02-notfound.png)

**L10-03 基础转发：分发路由 → BACKEND → 本地 echo 后端（PASS）**

![L10-03](evidence/10-data-plane/L10-03-basic-response.png)

**L10-04 分发路由：HEADER 条件分流到不同后端（PASS）**

![L10-04](evidence/10-data-plane/L10-04-dispatch-v1.png)

**L10-05 Mock 插件：固定响应短路转发（PASS）**

![L10-05](evidence/10-data-plane/L10-05-mock-response.png)

**L10-06 KeyAuth 插件：无 key 401 / 有 key 200（PASS）**

![L10-06](evidence/10-data-plane/L10-06-auth-no-key.png)

**L10-07 Bypass 动态放行：命中规则跳过 KeyAuth，未命中仍需鉴权（PASS）**

![L10-07](evidence/10-data-plane/L10-07-bypass-health-no-key.png)

**L10-08 Rewrite 插件：请求路径改写后转发（PASS）**

![L10-08](evidence/10-data-plane/L10-08-rewrite-response.png)

**L10-09 热更新：下线路由 45s 内摘除，重新发布恢复（PASS）**

![L10-09](evidence/10-data-plane/L10-09-before-offline.png)

**L10-10 下游不可达：统一错误信封（PASS）**

![L10-10](evidence/10-data-plane/L10-10-unreachable.png)

**L10-11 批量发布：两条路由发布后数据面生效（PASS）**

![L10-11](evidence/10-data-plane/L10-11-bulk-route1.png)

**L10-12 版本回滚数据面生效：v1 上游 19101 → v2 19102 → 回滚 v1 回 19101（PASS）**

![L10-12](evidence/10-data-plane/L10-12-before-rollback-v2.png)
