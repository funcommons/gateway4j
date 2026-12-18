package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiException;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.UiLayoutService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * UI 布局端点（S27-B1）：{@code /v1/ui/layouts/{key}} 三端点——路由拓扑页节点位置
 * 的服务端存储，<b>多用户共用同一份布局</b>。它是视图状态，不是网关配置：<b>不参与
 * 配置同步（不发 ConfigChangeEvent、不进配置指纹）、不进快照 / 导入导出 / 回滚、
 * 不审计</b>（归因只落记录的 updated_by）。
 *
 * <p>权限口径照仓内既有写端点（ADR-005 同代控制器）：类上 {@code @RequiresToken("BEARER")}
 * 只做 token 校验，后端不做细粒度权限——<b>写权限由前端按 {@code route:edit} 控制</b>。
 * 限流按 ADR-005 双钉：PATCH 方法注解 60 次/分钟/IP（拖拽保存高频）+ DELETE 30 次/分钟/IP
 * （手动重置），yml {@code path-patterns} 覆盖 {@code /v1/ui/layouts/**}
 * （WriteEndpointRateLimitCoverageTest 钉住；GET 无注解，落 default-limit 600 兜底）。</p>
 */
@RestController
@RequestMapping("/v1/ui/layouts")
@RequiresToken("BEARER")
@Tag(name = "画布布局", description = "路由拓扑画布节点坐标的读写与重置")
public class UiLayoutController {

    /** 布局键白名单（票面 {@code ^[a-z0-9][a-z0-9_-]{0,39}$}，总长 ≤ 40 = 列宽 VARCHAR(40)）。 */
    private static final Pattern LAYOUT_KEY = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,39}$");

    private final UiLayoutService uiLayoutService;

    public UiLayoutController(UiLayoutService uiLayoutService) {
        this.uiLayoutService = uiLayoutService;
    }

    @Operation(
            summary = "读取拓扑画布节点布局",
            description = "按布局键读取服务端持久化的节点坐标（多用户共享同一份视图布局）。记录不存在时返回空布局 `version=\"0\"`。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回节点坐标映射",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "layout_key": "route-topology",
                                        "version": "5",
                                        "positions": {"2133463966228357122": {"x": 320, "y": 140}},
                                        "updated_by": "admin"
                                      },
                                      "success": true
                                    }
                                    """)))
            }
    )
    @GetMapping("/{key}")
    public ApiResponse<Map<String, Object>> get(
            @Parameter(description = "布局标识键（须匹配 ^[a-z0-9][a-z0-9_-]{0,39}$）", example = "route-topology")
            @PathVariable("key") String key) {
        requireValidKey(key);
        return ApiResponse.success(uiLayoutService.get(key));
    }

    /**
     * 合并写（补丁：给出的节点位置覆盖同键旧值，null 删除该节点；version +1，
     * updated_by = 当前操作人；多用户并发各改不同节点互不覆盖）。body 整体收
     * {@code JsonNode}——positions 缺失 / 非对象等一切坏形状都由 Service 层
     * LayoutPositions 统一转 10100（不产生 400 / 500 裸错）。
     */
    @Operation(
            summary = "增量合并保存画布节点坐标",
            description = "将请求体 `positions` 中的节点坐标增量合并到服务端布局中（值为 `null` 表示删除该节点坐标）。不触发网关配置同步与审计。",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "节点坐标补丁对象，key 为路由 ID，value 为 {x, y} 或 null",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "positions": {
                                "2133463966228357122": {"x": 360, "y": 180}
                              }
                            }
                            """))
            )
    )
    @RateLimit(limit = 60, window = "1m", scope = "ip")
    @PatchMapping("/{key}")
    public ApiResponse<Map<String, Object>> patch(
            @Parameter(description = "布局标识键", example = "route-topology") @PathVariable("key") String key,
            @RequestBody JsonNode body) {
        requireValidKey(key);
        return ApiResponse.success(uiLayoutService.patch(key, body));
    }

    @Operation(
            summary = "重置画布布局",
            description = "清空指定布局键的所有手工拖拽坐标，恢复为自动排版状态（幂等操作，记录不存在同样返回成功）。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{key}")
    public ApiResponse<Map<String, Object>> reset(
            @Parameter(description = "布局标识键", example = "route-topology") @PathVariable("key") String key) {
        requireValidKey(key);
        return ApiResponse.success(uiLayoutService.reset(key));
    }

    /** 路径变量纯入参校验（10100，先于 Service——零触库）。 */
    private static void requireValidKey(String key) {
        if (key == null || !LAYOUT_KEY.matcher(key).matches()) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "layout_key 非法：" + key + "（须匹配 ^[a-z0-9][a-z0-9_-]{0,39}$）");
        }
    }
}
