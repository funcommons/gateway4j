package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.web.ApiException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B4 导入包结构校验（docs/archive/ui-v2/实施契约.md §16.1）：名称/路径/上游正则复用
 * 创建口径、嵌套深度 ≤5、子路由数量上限；importRoutes 与 validateImport 同一入口。
 * 直接打 {@link RouteTransferService#checkPackageStructure}（package-private，
 * 无 DB 依赖）。
 */
class RoutePackageStructureGuardTest {

    private final RouteTransferService service = new RouteTransferService(
            null, null, null, null, null,
            new fun.commons.gateway4j.engine.route.validator.RouteValidator());

    private static RoutePackage.RouteNode node(String name, String type, String path,
                                               String upstream, List<RoutePackage.RouteNode> children) {
        return new RoutePackage.RouteNode(name, type, path, upstream, 0, null,
                null, null, children, null, null, null);
    }

    @Test
    void validPackagePasses() {
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(
                node("api_gateway", "DISPATCH", "/api/**", null,
                        List.of(node("payment_service", "BACKEND", "/api/pay/**",
                                "http://127.0.0.1:9001", null))),
                node("static_route", "BACKEND", "/static/**", "https://cdn.internal:8443", null)),
                null);
        assertDoesNotThrow(() -> service.checkPackageStructure(pkg));
    }

    @Test
    void illegalRouteNameIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("bad name!", "BACKEND", "/x/**", "http://127.0.0.1:9300", null)), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("名称"), e.getMessage());
    }

    @Test
    void blankRouteNameIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("   ", "BACKEND", "/x/**", "http://127.0.0.1:9300", null)), null);
        assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
    }

    @Test
    void illegalPathIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("ok_route", "BACKEND", "no-leading-slash", "http://127.0.0.1:9300", null)),
                null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("路径"), e.getMessage());
    }

    @Test
    void illegalUpstreamSchemeIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("ok_route", "BACKEND", "/x/**", "ftp://127.0.0.1:21", null)), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("上游"), e.getMessage());
    }

    @Test
    void illegalNestedChildNameIsRejectedToo() {
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(
                node("ok_root", "DISPATCH", "/x/**", null,
                        List.of(node("bad child", "BACKEND", "/y/**", "http://127.0.0.1:9300", null)))),
                null);
        assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
    }

    @Test
    void depthBeyondFiveIsRejected() {
        // 6 层嵌套（root + 5 层 children）
        RoutePackage.RouteNode deep = node("leaf_route", "BACKEND", "/l/**", "http://127.0.0.1:9300", null);
        for (int i = 0; i < 5; i++) {
            deep = node("level_" + i, "DISPATCH", "/l" + i + "/**", null, List.of(deep));
        }
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(deep), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("深度"), e.getMessage());
    }

    @Test
    void exactlyFiveLevelsDeepIsAccepted() {
        RoutePackage.RouteNode deep = node("leaf_route", "BACKEND", "/l/**", "http://127.0.0.1:9300", null);
        for (int i = 0; i < 4; i++) {
            deep = node("level_" + i, "DISPATCH", "/l" + i + "/**", null, List.of(deep));
        }
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(deep), null);
        assertDoesNotThrow(() -> service.checkPackageStructure(pkg));
    }

    @Test
    void routeCountOverLimitIsRejected() {
        List<RoutePackage.RouteNode> many = new ArrayList<>();
        for (int i = 0; i <= 200; i++) {
            many.add(node("route_" + i, "BACKEND", "/r" + i + "/**", "http://127.0.0.1:9300", null));
        }
        RoutePackage pkg = new RoutePackage("1.0", null, many, null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("数量"), e.getMessage());
    }

    @Test
    void exactlyLimitCountIsAccepted() {
        List<RoutePackage.RouteNode> many = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            many.add(node("route_" + i, "BACKEND", "/r" + i + "/**", "http://127.0.0.1:9300", null));
        }
        RoutePackage pkg = new RoutePackage("1.0", null, many, null);
        assertDoesNotThrow(() -> service.checkPackageStructure(pkg));
    }

    @Test
    void emptyRoutesListIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("不能为空"), e.getMessage());
    }

    @Test
    void bogusRouteTypeIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("ok_route", "BOGUS", "/x/**", "http://127.0.0.1:9300", null)), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("路由类型"), e.getMessage());
    }

    @Test
    void nullRouteTypeIsRejected() {
        RoutePackage pkg = new RoutePackage("1.0", null,
                List.of(node("ok_route", null, "/x/**", "http://127.0.0.1:9300", null)), null);
        ApiException e = assertThrows(ApiException.class, () -> service.checkPackageStructure(pkg));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("路由类型"), e.getMessage());
    }
}
