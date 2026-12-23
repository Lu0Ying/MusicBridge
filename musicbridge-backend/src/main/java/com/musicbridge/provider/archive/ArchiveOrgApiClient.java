package com.musicbridge.provider.archive;

import com.musicbridge.provider.error.ProviderException;

import java.util.List;
import java.util.Optional;

/**
 * Internet Archive 只读客户端：检索公开音频条目并读取条目元数据。
 */
public interface ArchiveOrgApiClient {

    List<ArchiveOrgSearchHit> search(String title, int rows);

    Optional<ArchiveOrgItem> metadata(String identifier) throws ProviderException;
}
