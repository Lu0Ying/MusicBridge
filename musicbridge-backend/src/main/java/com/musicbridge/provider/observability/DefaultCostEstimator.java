package com.musicbridge.provider.observability;

import com.musicbridge.config.ProviderProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 默认成本估算：单价 × 调用单位，单价来自配置。
 * <p>Provider 未配置或单价缺失时返回 {@code null}，表示成本未知；不得估算或伪造价格。
 * Phase 0 仅做线性估算，不做套餐阶梯、汇率与重试放大。</p>
 */
@Component
public class DefaultCostEstimator implements CostEstimator {

    private final ProviderProperties properties;

    public DefaultCostEstimator(ProviderProperties properties) {
        this.properties = properties;
    }

    @Override
    public BigDecimal estimate(String providerId, int requestUnits) {
        ProviderProperties.ProviderSetting setting = properties.getEntries().get(providerId);
        if (setting == null || setting.getCostPerUnit() == null) {
            return null;
        }
        return setting.getCostPerUnit().multiply(BigDecimal.valueOf(Math.max(requestUnits, 1)));
    }
}
