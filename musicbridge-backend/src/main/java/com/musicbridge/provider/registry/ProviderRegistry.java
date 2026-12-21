package com.musicbridge.provider.registry;

import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.preview.PreviewProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Provider 注册表：负责注册、按能力检索与启用状态校验。
 * <p>选择、降级、熔断由 ProviderManager 负责，本类不发起调用。</p>
 */
@Component
public class ProviderRegistry {

    /** 必须配置 API Key 才能工作的 Provider；缺失时不得参与选路 */
    private static final Set<String> API_KEY_REQUIRED_PROVIDERS = Set.of("audd");
    private static final Logger logger = LoggerFactory.getLogger(ProviderRegistry.class);

    private final Map<String, MusicProvider> providers = new LinkedHashMap<>();
    private final ProviderProperties properties;

    public ProviderRegistry(List<MusicProvider> providers, ProviderProperties properties, Environment environment) {
        this.properties = properties;
        providers.forEach(this::add);
        disableProvidersMissingApiKey();
        guardMockProviders(environment);
    }

    /**
     * 缺少 API Key 的 Provider 在启动期即置为 disabled，避免“显示启用却必然失败”。
     * <p>当前只有 AudD 需要 Key：未设置 {@code AUDD_API_KEY} 时即便 {@code enabled=true}
     * （例如 MVP profile 打开了 {@code AUDD_RECOGNITION_ENABLED}）也不参与选路，
     * 更不会发起任何真实请求。</p>
     */
    private void disableProvidersMissingApiKey() {
        API_KEY_REQUIRED_PROVIDERS.forEach(providerId -> {
            MusicProvider provider = providers.get(providerId);
            ProviderProperties.ProviderSetting setting = properties.getEntries().get(providerId);
            if (provider == null || setting == null || !setting.isEnabled()) {
                return;
            }
            ProviderConfigStatus status = provider.checkConfig();
            if (status.ready()) {
                return;
            }
            setting.setEnabled(false);
            logger.warn("Provider {} 配置不完整 {}，已置为 disabled（不参与选路）",
                    providerId, status.missingItems());
        });
    }

    /**
     * Mock Provider 只允许在 local/test profile 启用；其他 profile（含 prod/remote 与未显式指定 profile）
     * 一旦启用 mock-* 直接启动失败，确保 Mock 无法进入生产选路。
     */
    private void guardMockProviders(Environment environment) {
        List<String> profiles = List.of(environment.getActiveProfiles());
        boolean localOrTest = !profiles.isEmpty()
                && profiles.stream().allMatch(profile -> "local".equals(profile) || "test".equals(profile));
        if (localOrTest) {
            return;
        }
        List<String> enabledMocks = properties.getEntries().entrySet().stream()
                .filter(entry -> entry.getKey().startsWith("mock-") && entry.getValue().isEnabled())
                .map(Map.Entry::getKey)
                .toList();
        if (!enabledMocks.isEmpty()) {
            throw new IllegalStateException("仅 local/test profile 允许启用 Mock Provider，当前 profiles="
                    + profiles + " 违规启用: " + enabledMocks);
        }
    }

    private void add(MusicProvider provider) {
        if (provider == null || provider.id() == null || provider.id().isBlank()) {
            throw new IllegalArgumentException("Provider 必须有非空 id");
        }
        MusicProvider previous = providers.putIfAbsent(provider.id(), provider);
        if (previous != null) {
            throw new IllegalStateException("Provider id 重复: " + provider.id());
        }
    }

    /** 测试可注册临时 Provider；生产由 Spring 注入列表完成注册 */
    public synchronized void register(MusicProvider provider) {
        add(provider);
    }

    public Optional<MusicProvider> find(String providerId) {
        return Optional.ofNullable(providers.get(providerId));
    }

    public List<MusicProvider> all() {
        return new ArrayList<>(providers.values());
    }

    /**
     * 按能力过滤并按优先级升序返回（数字越小优先级越高）。
     */
    public List<MusicProvider> candidates(ProviderCapability capability) {
        return providers.values().stream()
                .filter(provider -> provides(provider, capability))
                .sorted(Comparator.comparingInt(provider -> properties.settingFor(provider.id()).getPriority()))
                .toList();
    }

    /**
     * 能力判定。
     * <p>声明的主能力一致即视为提供该能力；试听（PREVIEW）额外允许由主能力为 METADATA 的
     * Provider 同时提供——iTunes 的元数据与试听来自同一上游、同一限流与同一份配置，
     * 拆成两个 providerId 会引入重复配置条目和相互独立（实际并未独立）的限流与熔断。</p>
     */
    private static boolean provides(MusicProvider provider, ProviderCapability capability) {
        if (provider.capability() == capability) {
            return true;
        }
        return capability == ProviderCapability.PREVIEW && provider instanceof PreviewProvider;
    }

    public List<MusicProvider> enabledCandidates(ProviderCapability capability) {
        return candidates(capability).stream()
                .filter(this::routable)
                .toList();
    }

    /**
     * 可参与选路 = 配置已启用 + 静态配置完整。
     * <p>需要 API Key 的 Provider（当前为 AudD）在未配置 Token 时即使显式 enabled=true 也不参与选路，
     * 避免“带病调用”后才在运行时被动停用；其余 Provider 只看 enabled 开关。</p>
     */
    private boolean routable(MusicProvider provider) {
        if (!properties.settingFor(provider.id()).isEnabled()) {
            return false;
        }
        if (!API_KEY_REQUIRED_PROVIDERS.contains(provider.id())) {
            return true;
        }
        return provider.checkConfig().ready();
    }
}
