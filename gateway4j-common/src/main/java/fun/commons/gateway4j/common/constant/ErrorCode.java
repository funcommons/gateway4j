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
    UPSTREAM_TIMEOUT(50400, "上游响应超时");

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
