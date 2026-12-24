package com.musicbridge.web.settings;

import com.musicbridge.security.AuthContext;
import com.musicbridge.settings.ServiceStatusService;
import com.musicbridge.settings.SettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设置端点：歌词偏好与 Provider 非密钥配置；不返回任何 API Key。
 */
@RestController
@RequestMapping(path = "/api/v1/settings", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Settings", description = "歌词偏好与 Provider 配置")
public class SettingsController {

    private final SettingsService service;
    private final ServiceStatusService statusService;

    @Autowired
    public SettingsController(SettingsService service, ServiceStatusService statusService) {
        this.service = service;
        this.statusService = statusService;
    }

    /** 兼容既有接口测试：仅覆盖设置读写端点 */
    public SettingsController(SettingsService service) {
        this(service, null);
    }

    @GetMapping
    @Operation(summary = "读取当前用户设置与 Provider 配置状态")
    public SettingsService.SettingsView get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext) {
        return service.get(authContext.userId());
    }

    @GetMapping("/service-status")
    @Operation(summary = "读取非敏感服务状态（数据库、Argos 模型、试听开关、扩展配对）")
    public ServiceStatusService.ServiceStatus serviceStatus() {
        if (statusService == null) {
            throw new IllegalStateException("ServiceStatusService 未注入");
        }
        return statusService.status();
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "保存歌词/翻译偏好与 Provider 配置（DeepL Key 只写入不返回）")
    public SettingsService.SettingsView update(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody SettingsService.SettingsUpdateRequest request) {
        return service.update(authContext.userId(), request);
    }
}
