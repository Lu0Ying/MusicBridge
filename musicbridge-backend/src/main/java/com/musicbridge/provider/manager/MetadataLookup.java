package com.musicbridge.provider.manager;

import com.musicbridge.provider.dto.MetadataRecord;

/**
 * 元数据查询结果 + 是否命中既有缓存。
 * <p>{@code cached} 只反映 ProviderManager 的 METADATA 缓存命中，不引入第二层缓存，
 * 以免"缓存命中"出现两套互相矛盾的判断。</p>
 */
public record MetadataLookup(MetadataRecord record, boolean cached) {
}
