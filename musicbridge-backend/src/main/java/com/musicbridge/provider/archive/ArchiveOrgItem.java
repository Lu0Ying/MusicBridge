package com.musicbridge.provider.archive;

import java.util.List;

/**
 * Internet Archive 条目元数据：许可与访问限制是能否提供完整下载的判定依据。
 */
public record ArchiveOrgItem(String identifier,
                             String title,
                             List<String> creators,
                             String licenseUrl,
                             boolean accessRestricted,
                             List<ArchiveOrgFile> files) {

    public ArchiveOrgItem {
        creators = creators == null ? List.of() : List.copyOf(creators);
        files = files == null ? List.of() : List.copyOf(files);
    }
}
