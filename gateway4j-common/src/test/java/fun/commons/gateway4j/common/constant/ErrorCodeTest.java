package fun.commons.gateway4j.common.constant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ErrorCodeTest {

    @Test
    void codeValues() {
        assertEquals(10601, ErrorCode.ROUTE_NOT_FOUND.code());
        assertEquals(10608, ErrorCode.PLUGIN_NOT_FOUND.code());
        assertEquals(10602, ErrorCode.PLUGIN_EXECUTION_FAILED.code());
        assertEquals(10603, ErrorCode.CYCLIC_REFERENCE.code());
        assertEquals(10604, ErrorCode.DEPTH_EXCEEDED.code());
        assertEquals(10605, ErrorCode.CONFIG_SYNC_FAILED.code());
        assertEquals(10606, ErrorCode.PLUGIN_LOAD_FAILED.code());
        assertEquals(10607, ErrorCode.SERVICE_UNAVAILABLE.code());
        assertEquals(10699, ErrorCode.ENGINE_INTERNAL_ERROR.code());
        // S20-B1 出站地址守卫迁段：OUTBOUND_BLOCKED 从 10100（framework4j PARAM_ERROR
        // 同码异义）迁入 106xx 项目段，消灭「同码异义」——10100 回归纯请求校验语义
        assertEquals(10611, ErrorCode.OUTBOUND_BLOCKED.code());
        // S20-B1 错误码卫生（同码异义收口）：新码从 10610 起按段内空位分配
        assertEquals(10610, ErrorCode.IMPORT_PACKAGE_SIGNATURE_DENIED.code());
        assertEquals(10612, ErrorCode.USER_NOT_FOUND.code());
        assertEquals(10613, ErrorCode.USERNAME_CONFLICT.code());
        assertEquals(10614, ErrorCode.BINDING_NOT_FOUND.code());
        assertEquals(10615, ErrorCode.SNAPSHOT_NOT_FOUND.code());
        assertEquals(10616, ErrorCode.PUBLISHED_ROUTE_IMMUTABLE.code());
        assertEquals(10617, ErrorCode.PLUGIN_IDENTITY_CONFLICT.code());
        // S20-B4 遗留同码异义清理（CP2）：新码从 10618 起按段内空位分配
        assertEquals(10618, ErrorCode.CONDITION_NOT_FOUND.code());
        assertEquals(10619, ErrorCode.ROUTE_REFERENCED.code());
        assertEquals(10620, ErrorCode.SNAPSHOT_CORRUPTED.code());
        assertEquals(10621, ErrorCode.ROUTE_VERSION_NOT_FOUND.code());
        assertEquals(10622, ErrorCode.ENVIRONMENT_NOT_FOUND.code());
        // S14-B7 数据面 5xxxx 段（HTTP 502/504 镜像）
        assertEquals(50200, ErrorCode.UPSTREAM_UNREACHABLE.code());
        assertEquals(50400, ErrorCode.UPSTREAM_TIMEOUT.code());
        // S17-B1 数据面无匹配路由（HTTP 404 镜像）
        assertEquals(40400, ErrorCode.ROUTE_NOT_MATCHED.code());
        // S17-B2 分发错误语义（40401 镜像 HTTP 404；50202 镜像 HTTP 502）
        assertEquals(40401, ErrorCode.DISPATCH_NO_BRANCH_MATCHED.code());
        assertEquals(50202, ErrorCode.DISPATCH_TARGET_NOT_REGISTERED.code());
        // S18-B2 数据面出站守卫：50203 镜像 HTTP 502（上游地址被安全策略禁止）
        assertEquals(50203, ErrorCode.UPSTREAM_BLOCKED_BY_POLICY.code());
    }

    @Test
    void codeStr() {
        assertEquals("10601", ErrorCode.ROUTE_NOT_FOUND.codeStr());
        assertEquals("10699", ErrorCode.ENGINE_INTERNAL_ERROR.codeStr());
        assertEquals("10402", ErrorCode.ROUTE_VERSION_CONFLICT.codeStr());
        assertEquals("10611", ErrorCode.OUTBOUND_BLOCKED.codeStr());
        assertEquals("10610", ErrorCode.IMPORT_PACKAGE_SIGNATURE_DENIED.codeStr());
        assertEquals("10618", ErrorCode.CONDITION_NOT_FOUND.codeStr());
    }

    @Test
    void allCodesHaveNonEmptyMessage() {
        for (ErrorCode value : ErrorCode.values()) {
            assertNotNull(value.message(), "ErrorCode." + value.name() + " has null message");
            assertFalse(value.message().isEmpty(), "ErrorCode." + value.name() + " has empty message");
        }
    }

    @Test
    void codesIn106xxRange() {
        // 例外：ROUTE_VERSION_CONFLICT（P1-5 乐观锁）固定 10402 —— 跨 agent 契约
        // （前端按此码识别"请刷新"弹窗），且与 framework4j ApiCode.STATE_CONFLICT(10402)
        // 同码同义（状态冲突），API_CONTRACT §2.5 错误码表已含 10402。
        // 例外：UPSTREAM_UNREACHABLE / UPSTREAM_TIMEOUT（S14-B7 数据面上游失败）落
        // 5xxxx = HTTP 5xx 镜像段（50200/50400 镜像 HTTP 502/504，段位即语义），
        // 与管理面 10xxxx 段分离，API_CONTRACT §2.5 错误码表已含。
        // 例外：ROUTE_NOT_MATCHED（S17-B1 数据面无匹配路由）落 40400 = HTTP 404
        // 镜像段；DISPATCH_NO_BRANCH_MATCHED(40401) 同段（分发特化）。例外：
        // DISPATCH_TARGET_NOT_REGISTERED(50202) 落 5xxxx 镜像段（S17-B2，镜像 502）。
        // 同一数据面镜像段约定，API_CONTRACT §2.5 错误码表已含。
        // 例外：OUTBOUND_BLOCKED（S18-B2 出站地址守卫）S20-B1 起迁回 106xx 项目段
        // （原 10100 与 framework4j PARAM_ERROR 同码异义，靠 message 区分——收口后
        // 10100 回归纯请求校验语义），不再列入例外。
        var contractExceptions = java.util.Set.of(ErrorCode.ROUTE_VERSION_CONFLICT,
                ErrorCode.UPSTREAM_UNREACHABLE, ErrorCode.UPSTREAM_TIMEOUT,
                ErrorCode.ROUTE_NOT_MATCHED, ErrorCode.DISPATCH_NO_BRANCH_MATCHED,
                ErrorCode.DISPATCH_TARGET_NOT_REGISTERED,
                ErrorCode.UPSTREAM_BLOCKED_BY_POLICY);
        for (ErrorCode value : ErrorCode.values()) {
            if (contractExceptions.contains(value)) {
                continue;
            }
            assertTrue(value.code() >= 10600 && value.code() <= 10699,
                    "ErrorCode." + value.name() + " code " + value.code() + " not in 106xx range");
        }
        // 数据面 5xxxx 段自检：镜像段约束（5xx0x，紧贴其 HTTP 语义）
        assertEquals(50200, ErrorCode.UPSTREAM_UNREACHABLE.code());
        assertEquals(50400, ErrorCode.UPSTREAM_TIMEOUT.code());
        assertEquals(40400, ErrorCode.ROUTE_NOT_MATCHED.code());
        assertEquals(40401, ErrorCode.DISPATCH_NO_BRANCH_MATCHED.code());
        assertEquals(50202, ErrorCode.DISPATCH_TARGET_NOT_REGISTERED.code());
        assertEquals(50203, ErrorCode.UPSTREAM_BLOCKED_BY_POLICY.code());
    }

    @Test
    void codesAreUnique() {
        long distinctCount = java.util.Arrays.stream(ErrorCode.values())
                .map(ErrorCode::code)
                .distinct()
                .count();
        assertEquals(ErrorCode.values().length, distinctCount, "ErrorCode codes must be unique");
    }
}
