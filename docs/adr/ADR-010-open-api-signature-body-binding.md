# ADR-010：open-api 签名绑定请求体——上游缺口的本仓缓解

## 状态

已采纳（2026-12-03，S18-B9；契约 §16.1；上游修复待 framework4j 定夺）

## 背景

framework4j-signature 1.10.1 的 `computeBodyMd5` 在 preHandle 阶段从请求包装链找 `ContentCachingRequestWrapper` 读 body 字节算 md5——此时 `@RequestBody` 还没读流，admin-boot 又没有任何 body 缓存过滤器（幂等关闭），算出的是**空内容的 md5**。结果：X-Signature 实际完全不绑定 body，篡改 body 沿用旧签名照样进业务——HMAC 防篡改退化为「只绑 method+URI+时间戳+nonce」。这是上游缺口，本仓不动框架版本节奏，需在仓内缓解。候选方案：

1. 接受现状：签名只防重放不防篡改
2. fork / 修改 framework4j-signature 拦截器：框架版本节奏不归本批，上游 issue 待用户定夺
3. admin 侧在签名拦截器之前把 body 预读进可重放缓存

## 决策

采用方案 3（`OpenApiBodyCacheConfiguration`）：

- 仅 `/v1/open/*` 注册 `HIGHEST_PRECEDENCE` 过滤器，把请求包成 framework4j-web 的 `CachedBodyRequestWrapper` 并立即 `cacheBody()` 全量预读
- 签名拦截器沿链找到的即缓存齐全的 wrapper → bodyMd5 = md5(真实 body)，签名真正绑定 body；契约口径 `Base64(HMAC-SHA256(secret, "METHOD\nURI\nts\nnonce\nmd5(body)"))`（API_CONTRACT §15.1 已修）
- `@RequestBody` 走 `getInputStream()` 重放缓存字节——验签 / 幂等 / 参数解析三方读同一份字节
- multipart 请求跳过（流式上传不缓存；开放 API 当前无上传端点，双保险）
- 上游 issue 待用户定夺；上游修复落地后本过滤器可退役

## 理由

- 不复用 `ContentCachingRequestWrapper` 裸壳：它只能缓存「已经被读过的字节」且读完底层流耗尽、不能重放——必须主动预读一次
- 过滤器 order 最高：必须早于签名拦截器（preHandle）才有缓存可找

## 后果

- **正面**：签名语义与文档口径一致；open-api body 篡改从「可行」变「401」；验签 / 幂等 / 参数解析单一字节源
- **负面**：body 全量进内存（开放 API 报文小，可接受；大报文接口不得挂进 /v1/open/*）；过滤器是仓内补丁，升级 framework4j 后需复核是否仍需要
- **被否决**：方案 1（防篡改承诺形同虚设）；方案 2（框架版本节奏不归本批，上游 issue 待用户定夺）
- **实播证据**：契约 §16.1 S18-B9（复验口径：真实 body 签名 200 / 篡改 body 401 / 空 body md5 签名 401）；`OpenApiSignatureBodyBindingTest`；`OpenApiBodyCacheConfiguration` javadoc
