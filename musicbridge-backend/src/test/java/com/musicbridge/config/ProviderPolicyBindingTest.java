package com.musicbridge.config;

import com.musicbridge.common.RequestContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 预算配置统一：`musicbridge.providers.policy.*` 改动必须真实生效。
 */
class ProviderPolicyBindingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void defaultsMatchFrozenContract() {
        runner.run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertEquals(5, properties.getPolicy().getMaxExternalCallsPerTask());
            assertEquals(2, properties.getPolicy().getMaxSwitchesPerTask());
        });
    }

    @Test
    void customBudgetIsBoundAndFlowsIntoRequestContext() {
        runner.withPropertyValues(
                        "musicbridge.providers.policy.max-external-calls-per-task=1",
                        "musicbridge.providers.policy.max-switches-per-task=0")
                .run(context -> {
                    ProviderProperties properties = context.getBean(ProviderProperties.class);
                    assertEquals(1, properties.getPolicy().getMaxExternalCallsPerTask());
                    assertEquals(0, properties.getPolicy().getMaxSwitchesPerTask());

                    RequestContext requestContext = RequestContext.withBudget("user-1",
                            properties.getPolicy().getMaxExternalCallsPerTask(),
                            properties.getPolicy().getMaxSwitchesPerTask());
                    assertEquals(1, requestContext.budget().maxCalls());
                    assertEquals(0, requestContext.budget().maxSwitches());
                });
    }

    @Configuration
    @EnableConfigurationProperties(ProviderProperties.class)
    static class PropertiesConfig {
    }
}
