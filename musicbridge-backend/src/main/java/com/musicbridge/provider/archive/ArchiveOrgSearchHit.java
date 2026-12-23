package com.musicbridge.provider.archive;

import java.util.List;

/**
 * Internet Archive advancedsearch 命中项（仅保留检索与匹配需要的字段）。
 */
public record ArchiveOrgSearchHit(String identifier, String title, List<String> creators, String licenseUrl) {

    public ArchiveOrgSearchHit {
        creators = creators == null ? List.of() : List.copyOf(creators);
    }
}
