package com.musicbridge.library;

import java.util.List;

/**
 * 本地音乐导入曲库的命令：只包含从本地文件读取到的非敏感元数据。
 * <p>本地文件绝对路径只保存在桌面端本机索引中，不进入后端请求与数据库。</p>
 */
public record LocalImportCommand(
        String title,
        List<String> artists,
        String album,
        Integer durationMs) {
}
