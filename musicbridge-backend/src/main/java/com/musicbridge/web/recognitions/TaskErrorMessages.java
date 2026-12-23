package com.musicbridge.web.recognitions;

import java.util.Map;

/**
 * 任务级错误码 → 用户可见中文文案。
 * <p>{@code code} 保持稳定（与任务表 {@code error_code} 一致），只在展示层替换文案；
 * 未收录的 code 沿用原始 {@code error_message}，避免吞掉诊断信息。
 * 无匹配不是错误：{@code status=NO_MATCH} 且 {@code error} 为 null，客户端按 status 展示。</p>
 */
final class TaskErrorMessages {

    private static final Map<String, String> MESSAGES = Map.ofEntries(
            // 配置缺失 / 服务不可用：任务执行期没有可用 Provider，或 Provider 临时不可达
            Map.entry("PROVIDER_UNAVAILABLE", "识别服务暂不可用（可能未配置或已禁用），请稍后重试"),
            // 鉴权失败：API Key 缺失、错误或已失效
            Map.entry("PROVIDER_AUTH_INVALID", "识别服务鉴权失败，请检查 API Key 配置"),
            // 权限不足：账号无权访问该接口或曲库
            Map.entry("PROVIDER_PERMISSION_DENIED", "识别服务拒绝访问，请检查账号权限或订阅状态"),
            // 配置缺失：缺少 API Key、端点等必需配置
            Map.entry("PROVIDER_CONFIG_ERROR", "识别服务配置不完整（缺少 API Key 或服务地址），请检查配置"),
            // 额度耗尽
            Map.entry("PROVIDER_QUOTA_EXCEEDED", "识别服务额度已用尽，请稍后重试或更换账号"),
            // 限流
            Map.entry("PROVIDER_RATE_LIMITED", "识别请求过于频繁，已被限流，请稍后重试"),
            // 超时（任务级与 Provider 请求级区分）
            Map.entry("TIMEOUT", "识别超时，请重试"),
            Map.entry("PROVIDER_TIMEOUT", "识别服务响应超时，请检查网络后重试"),
            Map.entry("PROVIDER_NETWORK_ERROR", "无法连接识别服务，请检查网络后重试"),
            Map.entry("INVALID_AUDIO", "音频数据无效或格式不受支持，请重新录制或导入"),
            // 预算耗尽：本地停止对外请求
            Map.entry("BUDGET_EXCEEDED", "本次识别已超出调用预算，已停止对外请求"),
            // 服务重启中断
            Map.entry("INTERRUPTED_RESTART", "服务重启导致识别中断，请重新提交"),
            // 片段/授权在任务开始前后失效
            Map.entry("CLIP_EXPIRED", "音频片段已过期或被清理，请重新导入"),
            Map.entry("CONSENT_REVOKED", "上传授权已失效，请重新授权"));

    private TaskErrorMessages() {
    }

    static String message(String code, String fallback) {
        if (code == null) {
            return fallback;
        }
        return MESSAGES.getOrDefault(code, fallback);
    }
}
