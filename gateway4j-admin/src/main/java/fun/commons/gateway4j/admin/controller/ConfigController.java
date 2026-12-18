package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/v1/config")
@RequiresToken("BEARER")
@Tag(name = "配置同步", description = "管理端与网关数据面配置版本同步状态查询")
public class ConfigController {

    private final ConfigSyncStatusService configSyncStatusService;

    public ConfigController(ConfigSyncStatusService configSyncStatusService) {
        this.configSyncStatusService = configSyncStatusService;
    }

    @Operation(
            summary = "查询全局配置同步状态",
            description = "对比管理端数据库当前配置版本与网关数据面实际生效版本，返回 in_sync 是否已同步、数据面节点心跳及最后同步时间。",
            responses = {
                    @ApiResponse(responseCode = "200", description = "返回同步状态快照",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "available": true,
                                      "in_sync": true,
                                      "admin_version": 42,
                                      "gateway": {
                                        "version": 42,
                                        "route_count": 12,
                                        "updated_at": "2026-12-18T10:30:00+08:00"
                                      }
                                    }
                                    """)))
            }
    )
    @GetMapping("/sync-status")
    public Map<String, Object> syncStatus() {
        return configSyncStatusService.readSyncStatus();
    }
}
