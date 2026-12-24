package com.musicbridge.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * 跨源策略：只允许配置中显式列出的来源，空列表即默认拒绝。
 */
@Configuration
public class CorsConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public CorsFilter corsFilter(SecurityProperties properties) {
        List<String> origins = properties.getCors().getAllowedOrigins().stream()
                .filter(origin -> origin != null && !origin.isBlank())
                .map(String::trim)
                .toList();
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        configuration.setExposedHeaders(List.of("X-Trace-Id"));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // 更具体的扩展路径必须先注册：UrlBasedCorsConfigurationSource 按注册顺序取首个匹配
        CorsConfiguration extensionConfiguration = new CorsConfiguration();
        // 跨源响应头放行扩展协议；AuthFilter 会对 /api/v1/extension/** 严格校验 Origin 必须为扩展协议并校验配对令牌
        extensionConfiguration.setAllowedOriginPatterns(List.of("*"));
        extensionConfiguration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        extensionConfiguration.setAllowedHeaders(List.of("Content-Type", "X-MusicBridge-Extension-Token"));
        extensionConfiguration.setAllowCredentials(false);
        extensionConfiguration.setMaxAge(3600L);
        source.registerCorsConfiguration("/api/v1/extension/**", extensionConfiguration);
        source.registerCorsConfiguration("/api/**", configuration);
        return new CorsFilter(source);
    }
}
