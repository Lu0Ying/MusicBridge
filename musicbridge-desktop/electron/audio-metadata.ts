import { basename, extname } from 'node:path';
import { parseFile } from 'music-metadata';

/**
 * 本地音频文件元数据：只读标签与容器时长，不修改原文件。
 * 读取失败时退回文件名作为标题，不伪造艺人、专辑或时长。
 */
export interface LocalAudioMetadata {
  title: string;
  artists: string[];
  album: string | null;
  durationMs: number | null;
}

export const MAX_METADATA_TITLE_LENGTH = 512;
export const MAX_METADATA_ALBUM_LENGTH = 512;
export const MAX_METADATA_ARTISTS = 20;
export const MAX_METADATA_ARTIST_LENGTH = 200;

export async function readLocalAudioMetadata(filePath: string): Promise<LocalAudioMetadata> {
  const fallbackTitle = fallbackTitleFromPath(filePath);
  try {
    const parsed = await parseFile(filePath, { duration: true, skipCovers: true });
    const common = parsed.common;
    const title = sanitizeText(common.title, MAX_METADATA_TITLE_LENGTH) ?? fallbackTitle;
    const rawArtists = Array.isArray(common.artists) && common.artists.length > 0
      ? common.artists
      : (common.artist ? [common.artist] : []);
    const artists: string[] = [];
    const seen = new Set<string>();
    for (const raw of rawArtists) {
      const artist = sanitizeText(raw, MAX_METADATA_ARTIST_LENGTH);
      if (!artist || seen.has(artist)) {
        continue;
      }
      seen.add(artist);
      artists.push(artist);
      if (artists.length >= MAX_METADATA_ARTISTS) {
        break;
      }
    }
    const album = sanitizeText(common.album, MAX_METADATA_ALBUM_LENGTH);
    const seconds = parsed.format?.duration;
    const durationMs = typeof seconds === 'number' && Number.isFinite(seconds) && seconds > 0
      ? Math.round(seconds * 1000)
      : null;
    return { title, artists, album, durationMs };
  } catch {
    return { title: fallbackTitle, artists: [], album: null, durationMs: null };
  }
}

/** 标签文本消毒：控制字符转空格、压缩空白、限制长度；不编造缺省值 */
export function sanitizeText(value: unknown, maxLength: number): string | null {
  if (typeof value !== 'string') {
    return null;
  }
  const cleaned = value
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, maxLength)
    .trim();
  return cleaned || null;
}

export function fallbackTitleFromPath(filePath: string): string {
  const extension = extname(filePath);
  const withoutExtension = extension ? basename(filePath, extension) : basename(filePath);
  const title = sanitizeText(withoutExtension, MAX_METADATA_TITLE_LENGTH);
  return title ?? sanitizeText(basename(filePath), MAX_METADATA_TITLE_LENGTH) ?? '未命名音频';
}
