package com.musicbridge.security;

import java.util.Set;

/**
 * 上传授权 scope 白名单。
 * <p>{@link #RAW_AUDIO} 表示用户选择的音频文件上传；{@link #CAPTURE_LOOPBACK} 表示系统音频采集
 * （loopback）上传。两者都允许上传原始音频片段用于识曲，区别只在来源审计：采集来源必须能
 * 与文件上传区分，便于在授权与片段记录上追溯。</p>
 * <p>数据库列 {@code upload_consent.scope} 是 {@code VARCHAR(32)} 且没有枚举/CHECK 约束，
 * 因此新增取值不需要迁移；这里的白名单是唯一的应用层约束。</p>
 */
public final class UploadScope {

    public static final String RAW_AUDIO = "RAW_AUDIO";
    public static final String CAPTURE_LOOPBACK = "CAPTURE_LOOPBACK";
    public static final Set<String> SUPPORTED = Set.of(RAW_AUDIO, CAPTURE_LOOPBACK);
    /** Bean Validation 用的正则；必须与 {@link #SUPPORTED} 保持一致 */
    public static final String VALIDATION_PATTERN = "RAW_AUDIO|CAPTURE_LOOPBACK";

    private UploadScope() {
    }

    public static boolean supports(String scope) {
        return scope != null && SUPPORTED.contains(scope);
    }
}
