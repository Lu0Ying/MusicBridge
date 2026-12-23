import { useEffect, useRef, useState } from 'react';
import type { LyricsView } from '../types';
import { findActiveLyricIndex, lyricsTimelineEndMs } from '../../electron/lyrics-timeline';

export interface LyricsViewerProps {
  recordingId: string;
  title: string | null;
  durationMs: number | null;
  onClose: () => void;
}

function formatMs(ms: number): string {
  const totalSeconds = Math.max(0, Math.round(ms / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

function unavailableText(reason: string | null, detail: string | null, retryAfterSeconds: number | null): string {
  switch (reason) {
    case 'NO_LYRICS':
      return '未找到匹配歌词。';
    case 'UPSTREAM_LIMITED':
      return `歌词来源限流，请稍后重试${retryAfterSeconds ? `（约 ${retryAfterSeconds} 秒）` : ''}。`;
    case 'PROVIDER_UNAVAILABLE':
      return '歌词来源暂不可用，请稍后重试。';
    case 'MOCK_RESULT_NOT_USABLE':
      return '示例歌词不可用，不作为正式结果展示。';
    default:
      return detail || '暂无可显示的歌词。';
  }
}

/** 歌词查看弹层：普通歌词直接展示，时间轴歌词用最小时间轴进度控制同步高亮 */
export function LyricsViewer(props: LyricsViewerProps): JSX.Element {
  const { recordingId, title, durationMs, onClose } = props;
  const [lyrics, setLyrics] = useState<LyricsView | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [retryKey, setRetryKey] = useState(0);
  const [positionMs, setPositionMs] = useState(0);
  const [playing, setPlaying] = useState(false);
  const activeLineRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError('');
    setLyrics(null);
    void (async () => {
      try {
        const outcome = await window.musicbridge.getLyrics(recordingId);
        if (cancelled) {
          return;
        }
        if (!outcome.ok || !outcome.lyrics) {
          setError(
            `歌词加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
          );
          return;
        }
        setLyrics(outcome.lyrics);
      } catch (err) {
        if (!cancelled) {
          setError(`歌词加载异常：${err instanceof Error ? err.message : String(err)}`);
        }
      } finally {
        if (!cancelled) {
          setLoading(false);
        }
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [recordingId, retryKey]);

  const lines = lyrics?.available ? lyrics.lines : [];
  const endMs = lyricsTimelineEndMs(lines, durationMs);
  const activeIndex = findActiveLyricIndex(lines, positionMs);

  useEffect(() => {
    setPositionMs(0);
    setPlaying(false);
  }, [lyrics?.lyricsId, lyrics?.recordingId]);

  useEffect(() => {
    if (!playing || lines.length === 0 || endMs <= 0) {
      return;
    }
    let last = Date.now();
    const timer = setInterval(() => {
      const now = Date.now();
      const delta = now - last;
      last = now;
      setPositionMs((prev) => Math.min(endMs, prev + delta));
    }, 200);
    return () => clearInterval(timer);
  }, [playing, lines.length, endMs]);

  useEffect(() => {
    if (playing && endMs > 0 && positionMs >= endMs) {
      setPlaying(false);
    }
  }, [playing, positionMs, endMs]);

  useEffect(() => {
    activeLineRef.current?.scrollIntoView({ block: 'nearest' });
  }, [activeIndex]);

  return (
    <div className="detail-overlay" role="presentation" onClick={onClose}>
      <div
        className="detail-panel lyrics-panel"
        role="dialog"
        aria-modal="true"
        aria-label="歌词"
        onClick={(event) => event.stopPropagation()}
      >
        <header className="detail-head">
          <h3>歌词{title ? ` · ${title}` : ''}</h3>
          <button type="button" className="detail-close" onClick={onClose}>
            关闭
          </button>
        </header>

        {loading ? <p className="skipped">歌词加载中…</p> : null}
        {error ? (
          <div>
            <p className="failure">{error}</p>
            <button type="button" onClick={() => setRetryKey((value) => value + 1)}>
              重试
            </button>
          </div>
        ) : null}

        {!loading && !error && lyrics && !lyrics.available ? (
          <div>
            <p className="skipped">
              {unavailableText(lyrics.reason, lyrics.detail, lyrics.retryAfterSeconds)}
            </p>
            {lyrics.reason !== 'NO_LYRICS' ? (
              <button type="button" onClick={() => setRetryKey((value) => value + 1)}>
                重试
              </button>
            ) : null}
          </div>
        ) : null}

        {!loading && !error && lyrics?.available ? (
          <>
            <p className="hint">
              来源：{lyrics.source ?? '未知'} · {lyrics.lines.length > 0 ? '时间轴歌词' : '普通歌词'}
              {lyrics.language ? ` · 语言 ${lyrics.language}` : ''}
            </p>
            {lyrics.lines.length > 0 ? (
              <>
                <div className="lyrics-controls">
                  <button
                    type="button"
                    onClick={() => {
                      if (!playing && positionMs >= endMs) {
                        setPositionMs(0);
                      }
                      setPlaying((value) => !value);
                    }}
                  >
                    {playing ? '暂停时间轴' : '播放时间轴'}
                  </button>
                  <input
                    type="range"
                    min={0}
                    max={endMs}
                    step={100}
                    value={Math.min(positionMs, endMs)}
                    onChange={(event) => setPositionMs(Number(event.target.value))}
                    aria-label="歌词时间轴进度"
                  />
                  <span className="hint">
                    {formatMs(positionMs)} / {formatMs(endMs)}
                  </span>
                </div>
                <p className="hint">
                  当前无音频播放引擎：使用时间轴进度控制同步高亮（可拖动或点击歌词跳转）。
                </p>
                <div className="lyrics-lines">
                  {lyrics.lines.map((line, index) => (
                    <div
                      key={`${line.lineNo}-${line.startMs}-${index}`}
                      ref={index === activeIndex ? activeLineRef : null}
                      className={`lyric-line${index === activeIndex ? ' lyric-line-active' : ''}`}
                      onClick={() => setPositionMs(line.startMs)}
                    >
                      <span className="lyric-time">{formatMs(line.startMs)}</span>
                      <span className="lyric-text">{line.text}</span>
                    </div>
                  ))}
                </div>
              </>
            ) : lyrics.plainText ? (
              <pre className="lyrics-plain">{lyrics.plainText}</pre>
            ) : (
              <p className="skipped">该歌曲暂无可显示的歌词文本。</p>
            )}
          </>
        ) : null}
      </div>
    </div>
  );
}
