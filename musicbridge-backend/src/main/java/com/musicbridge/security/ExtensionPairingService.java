package com.musicbridge.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.settings.SettingsRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 浏览器扩展本地配对令牌：
 * <ul>
 *   <li>由后端生成并持久化到 app_setting（只在本地数据库），不写入 Git 或发布包；</li>
 *   <li>桌面端已登录用户可读取/重置；扩展通过 {@code X-MusicBridge-Extension-Token} 提交；</li>
 *   <li>只授权扩展端点，不暴露任何第三方 Provider Key。</li>
 * </ul>
 */
@Service
public class ExtensionPairingService {

    static final String APP_SETTING_KEY = "extension_pairing_token";
    private static final int TOKEN_BYTES = 32;

    private final SettingsRepository settingsRepository;
    private final SecurityProperties securityProperties;
    private final ObjectMapper objectMapper;
    private final SecureRandom random = new SecureRandom();

    public ExtensionPairingService(SettingsRepository settingsRepository,
                                   SecurityProperties securityProperties,
                                   ObjectMapper objectMapper) {
        this.settingsRepository = settingsRepository;
        this.securityProperties = securityProperties;
        this.objectMapper = objectMapper;
    }

    public synchronized String getOrCreateToken() {
        String stored = readStoredToken();
        if (stored != null) {
            return stored;
        }
        String token = newToken();
        writeToken(token);
        return token;
    }

    public synchronized String regenerateToken() {
        String token = newToken();
        writeToken(token);
        return token;
    }

    public boolean verify(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String stored = readStoredToken();
        if (stored == null) {
            return false;
        }
        return MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8),
                candidate.trim().getBytes(StandardCharsets.UTF_8));
    }

    public String boundUserId() {
        return securityProperties.getLocalUserId();
    }

    public boolean isConfigured() {
        return readStoredToken() != null;
    }

    private String readStoredToken() {
        return settingsRepository.findAppSetting(APP_SETTING_KEY)
                .map(this::parseToken)
                .filter(value -> value != null && !value.isBlank())
                .orElse(null);
    }

    private void writeToken(String token) {
        try {
            settingsRepository.upsertAppSetting(APP_SETTING_KEY, objectMapper.writeValueAsString(token));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("扩展配对令牌序列化失败", e);
        }
    }

    private String parseToken(String json) {
        try {
            return objectMapper.readValue(json, String.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
