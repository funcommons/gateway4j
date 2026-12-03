package fun.commons.gateway4j.common.constant;

public enum ErrorCode {

    ROUTE_NOT_FOUND(10601, "路由未找到"),
    /**
     * 乐观锁版本冲突（P1-5）：PATCH /v1/routes/{id} 携带的 expected_version 与当前
     * config_version 不一致。数值与 framework4j ApiCode.STATE_CONFLICT(10402) 对齐
     * （状态冲突语义即乐观锁冲突），message 覆盖为面向用户的可操作文案。
     */
    ROUTE_VERSION_CONFLICT(10402, "路由已被他人修改，请刷新后重试"),
    /**
     * 路由名冲突（S12-3 批量 Ingress 建路由）：同环境内 route_name 已存在
     * （对应唯一索引 uk_route_environment_name）。
     * <p>不复用 10402：10402 已被乐观锁冲突（{@link #ROUTE_VERSION_CONFLICT}）占用，
     * 且是跨 agent 契约（前端按该码弹「请刷新」），语义与「名称重复」不同；
     * ErrorCode 契约要求码值唯一且落在 106xx 段 → 本码取 10609。</p>
     */
    ROUTE_NAME_CONFLICT(10609, "路由名称已存在"),
    PLUGIN_NOT_FOUND(10608, "插件未找到"),
    PLUGIN_EXECUTION_FAILED(10602, "插件执行失败"),
    /**
     * S18-B2 出站地址守卫（docs/ui-v2/实施契约.md §16.1）：调试台真实回放的目标地址
     * 命中 CIDR 黑名单（link-local / 云元数据段）或非 http/https → 发请求前阻断，
     * 回业务错「目标地址被安全策略禁止」。
     * <p>S20-B1 错误码卫生：从 10100（framework4j {@code PARAM_ERROR} 同码异义，
     * 前端只能凭 message 区分）迁入 106xx 项目段 10611——「出站阻断」自此有独立
     * 码值，10100 回归纯请求校验语义。触发点 {@code DebugReplayService#replay}
     * （探测侧不走业务错，探测回 reachable=false + error 文案；管理面写路径守卫
     * {@code UpstreamPolicyGuard} 暂仍回 10100，统一进 10611 为后续票）。</p>
     */
    OUTBOUND_BLOCKED(10611, "目标地址被安全策略禁止"),
    /**
     * S20-B1 错误码卫生（同码异义收口）：导入包 HMAC 签名拒绝。原与请求参数错误
     * 同用 10100、前端只能凭 message 含「签名」分流
     * （{@code ImportExport.vue#isSignatureDenied}）→ 独立码值。触发点
     * {@code ImportPackageGuard#verifySignature}（缺头 / 不匹配 / 已篡改）。
     * message 保持含「签名」关键字，前端换码前的 message 分支不破。
     */
    IMPORT_PACKAGE_SIGNATURE_DENIED(10610, "导入包签名校验失败"),
    /**
     * S20-B1 错误码卫生：管理台用户不存在。原借 ROUTE_NOT_FOUND(10601)
     * 「路由未找到」+ message 覆写——同码异义收口。触发点 {@code UserService}
     * 的 update / delete / resetPassword。
     */
    USER_NOT_FOUND(10612, "用户未找到"),
    /**
     * S20-B1 错误码卫生：用户名唯一冲突。原借 CONFIG_SYNC_FAILED(10605)
     * 「配置同步失败」——同码异义收口。触发点 {@code UserService#validateUsernameUnique}。
     */
    USERNAME_CONFLICT(10613, "用户名已存在"),
    /**
     * S20-B1 错误码卫生：路由插件绑定不存在或不属于该路由。原借
     * ROUTE_NOT_FOUND(10601) + message 覆写——同码异义收口。触发点
     * {@code RouteBindingService#updateBinding / unbindPlugin}。
     */
    BINDING_NOT_FOUND(10614, "绑定不存在或不属于该路由"),
    /**
     * S20-B1 错误码卫生：导入快照不存在（回滚 / dry-run 预览）。原借
     * ROUTE_NOT_FOUND(10601) + message 覆写——同码异义收口（契约原话
     * 「S20 错误码表收口」）。触发点 {@code ImportSnapshotService#rollback /
     * previewRollback}。
     */
    SNAPSHOT_NOT_FOUND(10615, "快照不存在"),
    /**
     * S20-B1 错误码卫生：已发布路由不可直接修改（须先下线）。原借
     * CONFIG_SYNC_FAILED(10605)——同码异义收口。触发点
     * {@code RouteService#updateRouteWithBindings}、
     * {@code RouteCanvasApplyService#applyCanvas}（画布保存）。
     */
    PUBLISHED_ROUTE_IMMUTABLE(10616, "已发布路由不可直接修改，请先下线"),
    /**
     * S20-B1 错误码卫生：插件标识唯一冲突。原借 CONFIG_SYNC_FAILED(10605)——
     * 同码异义收口。触发点 {@code PluginService#validatePluginIdUnique}
     * （e2e data-plane-security 场景依赖「残留行 → 建同标识插件被拒」的语义）。
     */
    PLUGIN_IDENTITY_CONFLICT(10617, "插件标识已存在"),
    /**
     * S20-B4 遗留同码异义清理（CP2）：分发条件不存在或不属于该路由。原借
     * ROUTE_NOT_FOUND(10601)「路由未找到」+ message 覆写——路由本体存在，缺的是
     * 条件行，「不存在」类按 106xx 空位给独立码。触发点
     * {@code RouteService#updateCondition / deleteCondition}。
     */
    CONDITION_NOT_FOUND(10618, "分发条件不存在或不属于该路由"),
    /**
     * S20-B4：路由被其他分发路由的分支条件引用（gw_route_condition.target_route_id）
     * → 不可删除。原借 CONFIG_SYNC_FAILED(10605)「配置同步失败」——同码异义收口。
     * 「被引用不可删」按裁决新开码。触发点 {@code RouteService#deleteRoute}。
     */
    ROUTE_REFERENCED(10619, "路由被其他分发路由引用，不可删除"),
    /**
     * S20-B4：快照包体 JSON 损坏（导入快照回滚 / 版本快照 diff 读侧反序列化失败）。
     * 原借 CONFIG_SYNC_FAILED(10605)——数据损坏不是同步失败，按 106xx 空位新开码
     * （detail 区分导入快照 / 版本快照）。触发点
     * {@code ImportSnapshotService#loadSnapshotPackage}、
     * {@code RouteVersionService#readSnapshot}。
     */
    SNAPSHOT_CORRUPTED(10620, "快照数据损坏"),
    /**
     * S20-B4：路由版本快照行不存在（diff 指定的 config_version 无对应行）。
     * 原借 ROUTE_NOT_FOUND(10601)「路由未找到」+ message 覆写——路由本体存在，
     * 缺的是版本行。触发点 {@code RouteVersionService#requireVersion}。
     */
    ROUTE_VERSION_NOT_FOUND(10621, "路由版本不存在"),
    /**
     * S20-B4：环境不存在（该环境无任何路由）。原借 CONFIG_SYNC_FAILED(10605)——
     * 「不存在」类按 106xx 空位给独立码。触发点
     * {@code RouteEnvironmentDiffService#routesByName}。
     */
    ENVIRONMENT_NOT_FOUND(10622, "环境不存在"),
    CYCLIC_REFERENCE(10603, "检测到循环引用"),
    DEPTH_EXCEEDED(10604, "分发路由嵌套深度超限"),
    CONFIG_SYNC_FAILED(10605, "配置同步失败"),
    PLUGIN_LOAD_FAILED(10606, "插件加载失败"),
    SERVICE_UNAVAILABLE(10607, "后端服务不可用"),
    ENGINE_INTERNAL_ERROR(10699, "网关引擎内部错误"),
    /**
     * S14-B7 数据面上游失败错误码：管理面错误码集中在 10xxxx 段，而数据面网关自答
     * （上游连不上/读超时）落在 <b>5xxxx = HTTP 5xx 镜像段</b>——50200/50400 镜像
     * HTTP 502/504，段位即语义，与管理面 10xxxx 段互不重叠（唯一性契约见
     * ErrorCodeTest）。契约见 docs/API_CONTRACT.md §2.5 错误码表。
     * 上游连接建立失败（连接拒绝 {@code ConnectException}，含实测的
     * {@code AnnotatedConnectException} / {@code io.netty.channel.ConnectTimeoutException}）
     * 网关回 HTTP 502，body code=50200。
     * S15-B4-2 起触发条件再加「上游提前关闭连接」（Reactor Netty
     * {@code PrematureCloseException}）——nginx {@code upstream_prematurely_closed}
     * = 502；信封 message 由 {@code UpstreamErrorMappingFilter} 覆写为
     * 「上游连接提前关闭」（本常量 message 保持「上游不可达」；码值唯一契约不另开常量）。
     */
    UPSTREAM_UNREACHABLE(50200, "上游不可达"),
    /**
     * S14-B7 数据面上游读超时（Netty {@code ReadTimeoutException}/{@code TimeoutException}、
     * {@code java.util.concurrent.TimeoutException}）→ HTTP 504，body code=50400。
     * S15-B4-2 起不再含 Reactor Netty {@code PrematureCloseException}（上游接受了
     * 连接却提前关闭不是「超时」→ 改归 502/50200，见 {@link #UPSTREAM_UNREACHABLE}）。
     */
    UPSTREAM_TIMEOUT(50400, "上游响应超时"),
    /**
     * S17-B1 数据面无匹配路由（S-11）：SCG 没有任何路由命中时网关自答 HTTP 404 +
     * 统一信封（code=40400、message=无匹配路由、body 尾带 {@code trace_id}，与
     * {@code X-Trace-Id} 头同值），取代 Boot 兜底透出的 Spring 原文
     * （{@code {"message":"Not Found: No static resource …"}}，无 trace_id）。
     * 40400 镜像 HTTP 404，段位即语义（与 50200/50400 同一数据面镜像段约定）。
     * 口径边界：只覆盖「网关侧无匹配路由」——上游真实回的 404 是上游响应，
     * 原样透传不经本码；实现落点 gateway-boot {@code GatewayErrorAdvice}
     * （NoResourceFoundException 是 DispatcherHandler 异常解析层的产物，
     * SCG 过滤器链收不到，见该类类注）。
     */
    ROUTE_NOT_MATCHED(40400, "无匹配路由"),
    /**
     * S17-B2 分发路由无匹配分支：分发路由的 path 命中（SCG 路由匹配）但所有条件
     * （HEADER/QUERY/BODY/PATH/GROOVY 谓词）都不匹配 / 加权通道无可解析候选 →
     * 网关自答 HTTP 404 + 统一信封（code=40401、message=分发路由无匹配分支、
     * body 另含 {@code route_id}/{@code trace_id}）。40401 镜像 HTTP 404（40400
     * 的分发特化：40400 = 网关无任何路由命中，40401 = 命中了分发路由但无分支）。
     * 实现落点 {@code DispatchRoutingFilter}（解析期自答，不再落 Netty 兜底）。
     */
    DISPATCH_NO_BRANCH_MATCHED(40401, "分发路由无匹配分支"),
    /**
     * S17-B2 分支目标未注册：条件命中但目标路由是草稿/未发布/不存在（不在数据面
     * 已发布路由表），或目标 upstream 无效（既有「resolved to invalid upstream」
     * 并入本码）→ HTTP 502 + 统一信封（code=50202、message=分支目标未注册：{目标名}、
     * body 另含 {@code route_id}/{@code target_route}/{@code trace_id}）。
     * 50202 镜像 HTTP 502（5xxxx 数据面镜像段，紧贴 50200——两者都是「网关侧配置/
     * 上游不可用」，区别在归因：50200 = 转发期上游故障，50202 = 解析期分支目标缺陷，
     * 运维处置路径不同（前者查上游/网络，后者下发布草稿）。条件命中后不得静默
     * continue 到低优先级分支——流量落到操作者没有配置的分支会掩盖配置缺陷。
     * 加权（WEIGHT）通道按既有设计剔除不可解析候选（非本码触发路径）。
     */
    DISPATCH_TARGET_NOT_REGISTERED(50202, "分支目标未注册"),
    /**
     * S18-B2 数据面出站守卫：解析出的<b>最终上游 URL</b>（含分发分支解析目标）命中
     * CIDR 黑名单（link-local / 云元数据段）或非 http/https → 转发期在真实外连前
     * 自答 HTTP 502 + 统一信封（code=50203、message=目标地址被安全策略禁止、body 带
     * route_id/trace_id）。50203 镜像 HTTP 502（5xxxx 数据面镜像段，紧贴
     * 50200/50202——三者同段不同归因：50200 = 转发期上游故障，50202 = 解析期分支
     * 目标缺陷，50203 = 上游地址被安全策略禁止）。实现落点 engine
     * {@code OutboundGuardFilter}（判定按 URL 字符串 Caffeine 缓存，避免每请求 DNS）。
     */
    UPSTREAM_BLOCKED_BY_POLICY(50203, "目标地址被安全策略禁止");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }

    public String codeStr() {
        return String.valueOf(code);
    }
}
