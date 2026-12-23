package com.musicbridge.provider.archive;

/**
 * Internet Archive 条目中的一个文件。{@code privateFile} 或受限条目不得提供下载。
 */
public record ArchiveOrgFile(String name, String format, Long size, boolean privateFile, String source) {
}
