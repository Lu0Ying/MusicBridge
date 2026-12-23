package com.musicbridge.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动后恢复已保存的 Provider 非密钥覆盖配置（enabled / priority）。
 */
@Component
public class ProviderSettingsBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ProviderSettingsBootstrap.class);

    private final SettingsService settingsService;

    public ProviderSettingsBootstrap(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            settingsService.applyStoredProviderOverrides();
        } catch (RuntimeException e) {
            log.warn("恢复 Provider 设置失败，将沿用静态配置", e);
        }
    }
}
