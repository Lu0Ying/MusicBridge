package com.musicbridge.provider.archive;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.DownloadProperties;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.download.DownloadQuery;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Internet Archive 来源：许可、访问限制、标题/艺人匹配与格式选择。
 */
class ArchiveOrgDownloadProviderTest {

    private static final String LICENSE = "https://creativecommons.org/licenses/by-nc-sa/4.0/";

    @Test
    void returnsDownloadableFullFileOnlyWhenLicenseAndMatchConfirmed() {
        FakeClient client = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-1", "晴天", List.of("周杰伦"), LICENSE)),
                Optional.of(new ArchiveOrgItem("item-1", "晴天", List.of("周杰伦"), LICENSE, false,
                        List.of(
                                new ArchiveOrgFile("cover.jpg", "JPEG", 1000L, false, "original"),
                                new ArchiveOrgFile("notes.txt", "Text", 100L, false, "original"),
                                new ArchiveOrgFile("晴天.flac", "Flac", 30_000_000L, false, "original"),
                                new ArchiveOrgFile("晴天.mp3", "VBR MP3", 8_000_000L, false, "derivative")))));
        ArchiveOrgDownloadProvider provider = provider(client);

        List<DownloadSourceDescriptor> result = provider.search(
                new DownloadQuery("晴天", List.of("周杰伦"), "叶惠美", 269_000), ctx());

        assertEquals(1, result.size());
        DownloadSourceDescriptor source = result.get(0);
        assertTrue(source.downloadAllowed());
        assertTrue(source.usable());
        assertEquals("archiveorg", source.providerId());
        assertEquals("晴天.flac", source.fileName());
        assertEquals("FLAC", source.format());
        assertEquals("audio/flac", source.mimeType());
        assertEquals("CC BY-NC-SA 4.0", source.license());
        assertEquals(LICENSE, source.licenseUrl());
        assertEquals("https://archive.org/details/item-1", source.pageUrl());
        assertTrue(source.sourceUrl().startsWith("https://archive.org/download/item-1/"));
        assertTrue(source.sourceUrl().contains(".flac"));
        assertEquals("item-1/晴天.flac", source.sourceKey());
    }

    @Test
    void rejectsMissingLicenseRestrictedItemsAndWrongMatches() {
        FakeClient noLicense = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-1", "晴天", List.of("周杰伦"), null)),
                Optional.empty());
        assertTrue(provider(noLicense).search(query(), ctx()).stream().noneMatch(DownloadSourceDescriptor::usable),
                "无明确许可不得提供下载");
        assertTrue(provider(noLicense).search(query(), ctx()).stream()
                .anyMatch(item -> "LICENSE_NOT_ALLOWED".equals(item.unavailableReason())));

        FakeClient restricted = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-2", "晴天", List.of("周杰伦"), LICENSE)),
                Optional.of(new ArchiveOrgItem("item-2", "晴天", List.of("周杰伦"), LICENSE, true,
                        List.of(new ArchiveOrgFile("song.mp3", "MP3", 1000L, false, "original")))));
        assertTrue(provider(restricted).search(query(), ctx()).stream()
                .noneMatch(DownloadSourceDescriptor::usable), "受限访问条目不提供下载");
        assertTrue(provider(restricted).search(query(), ctx()).stream()
                .anyMatch(item -> "SOURCE_ACCESS_RESTRICTED".equals(item.unavailableReason())));

        FakeClient wrongArtist = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-3", "晴天", List.of("其他歌手"), LICENSE)),
                Optional.of(new ArchiveOrgItem("item-3", "晴天", List.of("其他歌手"), LICENSE, false,
                        List.of(new ArchiveOrgFile("song.mp3", "MP3", 1000L, false, "original")))));
        assertTrue(provider(wrongArtist).search(query(), ctx()).stream()
                .noneMatch(DownloadSourceDescriptor::usable), "艺人无交集不得误配");
        assertTrue(provider(wrongArtist).search(query(), ctx()).stream()
                .anyMatch(item -> "SOURCE_MISMATCH".equals(item.unavailableReason())));

        FakeClient wrongTitle = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-4", "晴天 (Live)", List.of("周杰伦"), LICENSE)),
                Optional.empty());
        assertTrue(provider(wrongTitle).search(query(), ctx()).stream()
                .noneMatch(DownloadSourceDescriptor::usable));
    }

    @Test
    void rejectsPrivateFilesAndUnsupportedFormats() {
        FakeClient client = new FakeClient(
                List.of(new ArchiveOrgSearchHit("item-1", "晴天", List.of("周杰伦"), LICENSE)),
                Optional.of(new ArchiveOrgItem("item-1", "晴天", List.of("周杰伦"), LICENSE, false,
                        List.of(
                                new ArchiveOrgFile("song.mp3", "MP3", 1000L, true, "original"),
                                new ArchiveOrgFile("page.html", "Web Page", 1000L, false, "original"),
                                new ArchiveOrgFile("../evil.mp3", "MP3", 1000L, false, "original"),
                                new ArchiveOrgFile("huge.flac", "Flac", 999_999_999_999L, false, "original")))));
        assertTrue(provider(client).search(query(), ctx()).stream()
                .noneMatch(DownloadSourceDescriptor::usable));
    }

    @Test
    void licenseParserOnlyAllowsCreativeCommonsAndPublicDomain() {
        assertTrue(ArchiveOrgDownloadProvider.licenseLabel(
                "http://creativecommons.org/licenses/by/4.0/").isPresent());
        assertTrue(ArchiveOrgDownloadProvider.licenseLabel(
                "https://creativecommons.org/publicdomain/zero/1.0/").isPresent());
        assertFalse(ArchiveOrgDownloadProvider.licenseLabel("https://example.com/license").isPresent());
        assertFalse(ArchiveOrgDownloadProvider.licenseLabel("https://creativecommons.org/licenses/unknown/1.0/")
                .isPresent());
        assertFalse(ArchiveOrgDownloadProvider.licenseLabel(null).isPresent());
    }

    private static ArchiveOrgDownloadProvider provider(ArchiveOrgApiClient client) {
        return new ArchiveOrgDownloadProvider(client, new ProviderProperties(), new DownloadProperties());
    }

    private static DownloadQuery query() {
        return new DownloadQuery("晴天", List.of("周杰伦"), null, 269_000);
    }

    private static RequestContext ctx() {
        return RequestContext.withBudget("user-1", 8, 1);
    }

    private static final class FakeClient implements ArchiveOrgApiClient {
        private final List<ArchiveOrgSearchHit> hits;
        private final Optional<ArchiveOrgItem> metadata;

        private FakeClient(List<ArchiveOrgSearchHit> hits, Optional<ArchiveOrgItem> metadata) {
            this.hits = hits;
            this.metadata = metadata;
        }

        @Override
        public List<ArchiveOrgSearchHit> search(String title, int rows) {
            return hits;
        }

        @Override
        public Optional<ArchiveOrgItem> metadata(String identifier) {
            return metadata;
        }
    }
}
