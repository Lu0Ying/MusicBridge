package com.musicbridge.provider.acrcloud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ACRCloud Identify Protocol V1 签名：使用固定时间戳与独立计算的已知 HMAC-SHA1 向量。
 */
class AcrCloudSignatureTest {

    private static final String ACCESS_KEY = "test-access-key";
    private static final String ACCESS_SECRET = "test-access-secret";
    private static final long TIMESTAMP = 1767225600L;
    /** 由 Python hmac.new(secret, string_to_sign, sha1) + base64 独立计算，非生产凭据 */
    private static final String EXPECTED = "vNHQr2jHR/KG8ku6xoyvcqx8GiQ=";

    @Test
    void stringToSignFollowsOfficialNewlineOrder() {
        assertEquals("POST\n/v1/identify\ntest-access-key\naudio\n1\n1767225600",
                AcrCloudSignature.stringToSign(ACCESS_KEY, TIMESTAMP));
    }

    @Test
    void hmacSha1Base64MatchesKnownVector() {
        assertEquals(EXPECTED, AcrCloudSignature.sign(ACCESS_SECRET, ACCESS_KEY, TIMESTAMP));
    }
}
