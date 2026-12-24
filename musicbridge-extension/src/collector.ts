import type { ActiveTabInfo, ContextPayload, PageVideoInfo } from './types';

export function newClientContextId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const bytes = new Uint8Array(16);
  for (let i = 0; i < bytes.length; i += 1) {
    bytes[i] = Math.floor(Math.random() * 256);
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export function isSupportedWebUrl(url: string): boolean {
  try {
    const parsed = new URL(url);
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:')
      && !!parsed.hostname && !parsed.username && !parsed.password;
  } catch {
    return false;
  }
}

export function normalizePlaybackPosition(valueMs: unknown): number | null {
  if (typeof valueMs !== 'number' || !Number.isFinite(valueMs) || valueMs < 0) {
    return null;
  }
  const ms = Math.round(valueMs);
  if (ms < 0 || ms > 24 * 60 * 60 * 1000) {
    return null;
  }
  return ms;
}

export function normalizeVideoTitle(value: unknown): string | null {
  if (typeof value !== 'string') {
    return null;
  }
  const trimmed = value.trim();
  if (!trimmed || trimmed.length > 512) {
    return null;
  }
  return trimmed;
}

export function buildContextPayload(
  tab: ActiveTabInfo,
  video: PageVideoInfo,
  capturedAt: string = new Date().toISOString(),
  clientContextId: string = newClientContextId()
): ContextPayload {
  const title = (tab.title ?? '').trim();
  if (!title) {
    throw new Error('无法读取当前网页标题');
  }
  if (!isSupportedWebUrl(tab.url)) {
    throw new Error('当前页面不是可采集的 http/https 网页（浏览器内部页面、本地文件等不支持）');
  }
  return {
    clientContextId,
    pageTitle: title.slice(0, 512),
    pageUrl: tab.url.trim().slice(0, 2048),
    videoTitle: video.videoAvailable ? normalizeVideoTitle(video.videoTitle) : null,
    playbackPositionMs: video.videoAvailable
      ? normalizePlaybackPosition(video.playbackPositionMs)
      : null,
    capturedAt
  };
}

export function formatPlaybackPosition(ms: number | null | undefined): string {
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms < 0) {
    return '不可用（页面未提供可读视频信息）';
  }
  const totalSeconds = Math.floor(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}（${ms} ms）`;
}
