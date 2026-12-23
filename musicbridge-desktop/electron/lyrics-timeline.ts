export interface TimedLyricLine {
  startMs: number;
  endMs?: number | null;
  text: string;
}

/**
 * 计算当前播放进度对应的歌词行下标。
 * 约定：行按 startMs 升序；等于时间戳时取最后一条（重复时间戳取靠后的行）；
 * 早于首行返回 -1；空行列表返回 -1。
 */
export function findActiveLyricIndex(lines: readonly TimedLyricLine[], positionMs: number): number {
  if (!lines || lines.length === 0 || !Number.isFinite(positionMs)) {
    return -1;
  }
  let active = -1;
  for (let i = 0; i < lines.length; i += 1) {
    if (lines[i].startMs <= positionMs) {
      active = i;
    }
  }
  return active;
}

/**
 * 时间轴歌词的预览总时长：优先使用歌曲时长，否则按最后一行开始时间 + 5 秒兜底。
 */
export function lyricsTimelineEndMs(lines: readonly TimedLyricLine[], durationMs: number | null): number {
  let lastStart = 0;
  if (lines && lines.length > 0) {
    for (const line of lines) {
      if (Number.isFinite(line.startMs) && line.startMs > lastStart) {
        lastStart = line.startMs;
      }
    }
  }
  const fallback = lines && lines.length > 0 ? lastStart + 5000 : 0;
  if (durationMs !== null && Number.isFinite(durationMs) && durationMs > 0) {
    return Math.max(durationMs, lastStart + 1000);
  }
  return fallback;
}
