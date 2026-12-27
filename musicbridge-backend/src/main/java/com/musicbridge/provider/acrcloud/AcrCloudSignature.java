package com.musicbridge.provider.acrcloud;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

/**
 * ACRCloud Identify Protocol V1 签名工具。
 * <p>签名原文严格按官方换行顺序构造；本类不记录签名原文、Access Secret 或请求内容。</p>
 */
public final class AcrCloudSignature {

    public static final String HTTP_METHOD = "POST";
    public static final String URI_PATH = "/v1/identify";
    public static final String DATA_TYPE = "audio";
    public static final String SIGNATURE_VERSION = "1";

    private AcrCloudSignature() {
    }

    public static String stringToSign(String accessKey, long timestampSeconds) {
        return String.join("\n", HTTP_METHOD, URI_PATH, accessKey, DATA_TYPE, SIGNATURE_VERSION,
                Long.toString(timestampSeconds));
    }

    public static String sign(String accessSecret, String accessKey, long timestampSeconds) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(accessSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] digest = mac.doFinal(stringToSign(accessKey, timestampSeconds)
                    .getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("ACRCloud 签名计算失败", e);
        }
    }
}
