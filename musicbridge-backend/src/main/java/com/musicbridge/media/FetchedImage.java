package com.musicbridge.media;

/**
 * 已取到内存的图片字节；不落盘、不转存、不生成缩略图。
 */
public record FetchedImage(byte[] bytes, String contentType) {
}
