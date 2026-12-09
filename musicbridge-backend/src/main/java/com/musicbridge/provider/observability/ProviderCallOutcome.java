package com.musicbridge.provider.observability;

/**
 * 单次外部 Provider 调用结果。缓存命中与熔断跳过不属于外部调用，不落库。
 */
public enum ProviderCallOutcome {
    SUCCESS,
    NO_MATCH,
    FAILURE,
    TIMEOUT
}
