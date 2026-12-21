package com.musicbridge.preview;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 试听合规阻塞状态应与当前桌面端实现一致：徽章与 courtesy 标注已实现，
 * 不得继续报告为未实现；真正未确认的试听用途限制必须保留。
 */
class PreviewComplianceTest {

    @Test
    void defaultTermsVerifiedIsFalseAndStreamingRemainsDisabled() {
        PreviewProperties properties = new PreviewProperties();
        PreviewCompliance compliance = new PreviewCompliance(properties);

        assertFalse(properties.isTermsVerified());
        assertFalse(compliance.streamingAllowed());
    }

    @Test
    void implementedBadgeAndCourtesyAreNoLongerReportedAsBlocking() {
        PreviewCompliance compliance = new PreviewCompliance(new PreviewProperties());

        List<String> conditions = compliance.blockingConditions();

        assertFalse(conditions.contains("STORE_BADGE_NOT_IMPLEMENTED"));
        assertFalse(conditions.contains("COURTESY_NOTICE_NOT_IMPLEMENTED"));
    }

    @Test
    void unresolvedConditionsRemainInDetail() {
        PreviewCompliance compliance = new PreviewCompliance(new PreviewProperties());

        List<String> conditions = compliance.blockingConditions();
        assertTrue(conditions.contains("STORE_PAGE_LINK_MISSING"));
        assertTrue(conditions.contains("INDEPENDENT_ENTERTAINMENT_UNCONFIRMED"));
        assertEquals(List.of("STORE_PAGE_LINK_MISSING", "INDEPENDENT_ENTERTAINMENT_UNCONFIRMED"), conditions);
        assertEquals("未确认满足 Apple Promo Content 条件：STORE_PAGE_LINK_MISSING,"
                + "INDEPENDENT_ENTERTAINMENT_UNCONFIRMED", compliance.unverifiedDetail());
    }
}
