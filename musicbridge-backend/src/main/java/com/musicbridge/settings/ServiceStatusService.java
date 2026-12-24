package com.musicbridge.settings;

import com.musicbridge.preview.PreviewCompliance;
import com.musicbridge.provider.argos.ArgosModelStatus;
import com.musicbridge.provider.argos.ArgosTranslateClient;
import com.musicbridge.security.ExtensionPairingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * M8 配置与部署体验：集中展示非敏感服务状态。
 * 不返回任何密钥；数据库探测不暴露连接串或异常堆栈。
 */
@Service
public class ServiceStatusService {

    private final JdbcTemplate jdbcTemplate;
    private final ArgosTranslateClient argosClient;
    private final PreviewCompliance previewCompliance;
    private final ExtensionPairingService pairingService;

    public ServiceStatusService(JdbcTemplate jdbcTemplate,
                                ArgosTranslateClient argosClient,
                                PreviewCompliance previewCompliance,
                                ExtensionPairingService pairingService) {
        this.jdbcTemplate = jdbcTemplate;
        this.argosClient = argosClient;
        this.previewCompliance = previewCompliance;
        this.pairingService = pairingService;
    }

    public ServiceStatus status() {
        LocalStatus database = probeDatabase();
        ArgosStatus argos = probeArgos();
        boolean auditionAllowed = previewCompliance.streamingAllowed();
        return new ServiceStatus("UP", database,
                new PreviewStatus(auditionAllowed,
                        auditionAllowed ? "试听已显式启用（仍受 M2 合规约束）" : "试听默认关闭",
                        auditionAllowed ? null : previewCompliance.unverifiedDetail()),
                argos, pairingService.isConfigured(), Instant.now());
    }

    private LocalStatus probeDatabase() {
        try {
            Integer value = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return new LocalStatus("UP", value != null && value == 1 ? "数据库可连接" : "数据库探测异常");
        } catch (RuntimeException e) {
            return new LocalStatus("DOWN", "数据库不可用，请检查 MySQL 配置与运行状态");
        }
    }

    private ArgosStatus probeArgos() {
        try {
            ArgosModelStatus status = argosClient.status("en", "zh-CN");
            return new ArgosStatus(status.available(), status.reason(), status.detail(),
                    "en", "zh-CN");
        } catch (RuntimeException e) {
            return new ArgosStatus(false, "ARGOS_NOT_INSTALLED", "Argos 本地进程不可用",
                    "en", "zh-CN");
        }
    }

    public record ServiceStatus(String backend,
                                LocalStatus database,
                                PreviewStatus preview,
                                ArgosStatus argosModel,
                                boolean extensionPairingConfigured,
                                Instant checkedAt) {
    }

    public record LocalStatus(String status, String detail) {
    }

    public record PreviewStatus(boolean enabled, String detail, String complianceDetail) {
    }

    public record ArgosStatus(boolean available, String reason, String detail,
                              String sampleSourceLanguage, String sampleTargetLanguage) {
    }
}
