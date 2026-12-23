package com.musicbridge.download;

import java.io.Closeable;
import java.io.InputStream;

/**
 * 已校验响应头与文件头的远程下载流。
 */
public interface RemoteDownloadStream extends Closeable {

    InputStream input();

    long contentLength();

    String contentType();

    String finalUrl();

    @Override
    void close();
}
