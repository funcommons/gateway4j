package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/v1/config")
@RequiresToken("BEARER")
public class ConfigController {

    private final ConfigSyncStatusService configSyncStatusService;

    public ConfigController(ConfigSyncStatusService configSyncStatusService) {
        this.configSyncStatusService = configSyncStatusService;
    }

    @GetMapping("/sync-status")
    public Map<String, Object> syncStatus() {
        return configSyncStatusService.readSyncStatus();
    }
}
