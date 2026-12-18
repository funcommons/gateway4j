package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.PluginRuntimeStatusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 内置插件数据面运行时状态查询（管理面只读，数据由 gateway4j-engine reload 后写入 Redis）。
 *
 * <p>key 不存在 / Redis 异常 → 200 + {@code {"available":false,"items":[]}}，
 * 前端据此静默降级（不显示接线徽标），绝不 500。</p>
 */
@RestController
@RequestMapping("/v1/plugins")
@RequiresToken("BEARER")
@Tag(name = "插件管理", description = "内置/Groovy/JAR 插件定义管理、共享插件链编排、Schema 校验与数据面运行时状态")
public class PluginRuntimeStatusController {

    private final PluginRuntimeStatusService pluginRuntimeStatusService;

    public PluginRuntimeStatusController(PluginRuntimeStatusService pluginRuntimeStatusService) {
        this.pluginRuntimeStatusService = pluginRuntimeStatusService;
    }

    /** 数据面插件接线状态：{@code [{plugin_id, phase, registered, updated_at}]}。 */
    @Operation(
            summary = "查询插件数据面运行时状态",
            description = "读取网关数据面最近一次 reload 后写入 Redis 的内置插件装配与注册状态。当 Redis 不可用或数据面尚未上报时静默降级返回 `available=false, items=[]`。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回数据面插件运行时状态列表",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "available": true,
                                        "items": [
                                          {"plugin_id": "dingtalk", "phase": "PRE", "registered": true, "updated_at": "2026-12-18T10:30:00+08:00"},
                                          {"plugin_id": "watermark", "phase": "POST", "registered": true, "updated_at": "2026-12-18T10:30:00+08:00"}
                                        ]
                                      },
                                      "success": true
                                    }
                                    """)))
            }
    )
    @GetMapping("/runtime-status")
    public ApiResponse<Map<String, Object>> runtimeStatus() {
        return ApiResponse.success(pluginRuntimeStatusService.readRuntimeStatus());
    }
}
