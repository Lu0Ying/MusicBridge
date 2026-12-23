import { useEffect, useRef, useState } from 'react';
import type { LyricsVariantView, LyricsView } from '../types';
import { findActiveLyricIndex, lyricsTimelineEndMs } from '../../electron/lyrics-timeline';
import {
  alignLyricRows,
  lyricUnavailableMessage,
  lyricVariantSummary
} from '../../electron/lyrics-layout';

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

/** 歌词查看弹层：原文/翻译/音译逐行对照 + 时间轴同步高亮（复用 M4 时间轴控制） */
export function LyricsViewer(props: LyricsViewerProps): JSX.Element {
  const { recordingId, title, durationMs, onClose } = props;
  const [lyrics, setLyrics] = useState<LyricsView | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [retryKey, setRetryKey] = useState(0);
  const [positionMs, setPositionMs] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [translation, setTranslation] = useState<LyricsVariantView | null>(null);
  const [transliteration, setTransliteration] = useState<LyricsVariantView | null>(null);
  const [translationLoading, setTranslationLoading] = useState(false);
  const [transliterationLoading, setTransliterationLoading] = useState(false);
  const [translationError, setTranslationError] = useState('');
  const [transliterationError, setTransliterationError] = useState('');
  const [showOriginal, setShowOriginal] = useState(true);
  const [showTranslation, setShowTranslation] = useState(true);
  const [showTransliteration, setShowTransliteration] = useState(true);
  const activeLineRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError('');
    setLyrics(null);
    setTranslation(null);
    setTransliteration(null);
    setTranslationError('');
    setTransliterationError('');
    setShowOriginal(true);
    setShowTranslation(true);
    setShowTransliteration(true);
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
        if (outcome.lyrics.available) {
          // 只读取已保存变体，不自动触发翻译/音译 Provider 调用
          try {
            const variantsOutcome = await window.musicbridge.getLyricsVariants(recordingId);
            if (!cancelled && variantsOutcome.ok && variantsOutcome.variants) {
              setTranslation(variantsOutcome.variants.translation);
              setTransliteration(variantsOutcome.variants.transliteration);
            }
          } catch {
            // 读取已缓存变体失败不影响原文歌词展示
          }
        }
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

  const originalLines = lyrics?.available ? lyrics.lines : [];
  const synced = originalLines.length > 0;
  const endMs = lyricsTimelineEndMs(originalLines, durationMs);
  const activeIndex = findActiveLyricIndex(originalLines, positionMs);
  const rows = lyrics?.available
    ? alignLyricRows(
        originalLines.map((line) => ({
          lineNo: line.lineNo,
          startMs: line.startMs,
          endMs: line.endMs,
          text: line.text
        })),
        lyrics.plainText,
        translation?.available ? translation.lines : null,
        transliteration?.available ? transliteration.lines : null
      )
    : [];

  useEffect(() => {
    setPositionMs(0);
    setPlaying(false);
  }, [lyrics?.lyricsId, lyrics?.recordingId]);

  useEffect(() => {
    if (!playing || !synced || endMs <= 0) {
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
  }, [playing, synced, endMs]);

  useEffect(() => {
    if (playing && endMs > 0 && positionMs >= endMs) {
      setPlaying(false);
    }
  }, [playing, positionMs, endMs]);

  useEffect(() => {
    activeLineRef.current?.scrollIntoView({ block: 'nearest' });
  }, [activeIndex]);

  async function handleTranslate(): Promise<void> {
    if (translationLoading) {
      return;
    }
    setTranslationLoading(true);
    setTranslationError('');
    try {
      const outcome = await window.musicbridge.translateLyrics(recordingId);
      if (!outcome.ok || !outcome.variant) {
        setTranslationError(
          `翻译请求失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      setTranslation(outcome.variant);
      if (outcome.variant.available) {
        setShowTranslation(true);
      }
    } catch (err) {
      setTranslationError(`翻译请求异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setTranslationLoading(false);
    }
  }

  async function handleTransliterate(): Promise<void> {
    if (transliterationLoading) {
      return;
    }
    setTransliterationLoading(true);
    setTransliterationError('');
    try {
      const outcome = await window.musicbridge.transliterateLyrics(recordingId);
      if (!outcome.ok || !outcome.variant) {
        setTransliterationError(
          `音译请求失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      setTransliteration(outcome.variant);
      if (outcome.variant.available) {
        setShowTransliteration(true);
      }
    } catch (err) {
      setTransliterationError(`音译请求异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setTransliterationLoading(false);
    }
  }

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
              {lyricUnavailableMessage(lyrics.reason, lyrics.detail, lyrics.retryAfterSeconds)}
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
              原文来源：{lyrics.source ?? '未知'} · {synced ? '时间轴歌词' : '普通歌词'}
              {lyrics.language ? ` · 语言 ${lyrics.language}` : ''}
            </p>

            <div className="actions lyrics-variant-actions">
              <button type="button" disabled={translationLoading} onClick={() => void handleTranslate()}>
                {translationLoading ? '翻译中…' : translation?.available ? '重新读取翻译' : '翻译'}
              </button>
              <button
                type="button"
                disabled={transliterationLoading}
                onClick={() => void handleTransliterate()}
              >
                {transliterationLoading ? '音译中…' : transliteration?.available ? '重新读取音译' : '音译'}
              </button>
              <label className="ack">
                <input
                  type="checkbox"
                  checked={showOriginal}
                  onChange={(event) => setShowOriginal(event.target.checked)}
                />
                原文
              </label>
              <label className="ack">
                <input
                  type="checkbox"
                  checked={showTranslation}
                  disabled={!translation?.available}
                  onChange={(event) => setShowTranslation(event.target.checked)}
                />
                翻译
              </label>
              <label className="ack">
                <input
                  type="checkbox"
                  checked={showTransliteration}
                  disabled={!transliteration?.available}
                  onChange={(event) => setShowTransliteration(event.target.checked)}
                />
                音译
              </label>
            </div>

            {translationLoading ? <p className="skipped">正在请求翻译…</p> : null}
            {translationError ? <p className="failure">{translationError}</p> : null}
            {translation && !translation.available ? (
              <p className="failure">
                翻译不可用：{lyricUnavailableMessage(translation.reason, translation.detail, translation.retryAfterSeconds)}
              </p>
            ) : null}
            {translation?.available ? <p className="hint">{lyricVariantSummary(translation)}</p> : null}

            {transliterationLoading ? <p className="skipped">正在请求音译…</p> : null}
            {transliterationError ? <p className="failure">{transliterationError}</p> : null}
            {transliteration && !transliteration.available ? (
              <p className="failure">
                音译不可用：
                {lyricUnavailableMessage(transliteration.reason, transliteration.detail, transliteration.retryAfterSeconds)}
              </p>
            ) : null}
            {transliteration?.available ? <p className="hint">{lyricVariantSummary(transliteration)}</p> : null}

            {synced ? (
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
                  当前无音频播放引擎：使用时间轴进度控制同步高亮（可拖动或点击歌词行跳转）。
                </p>
              </>
            ) : null}

            {rows.length > 0 ? (
              <div className={`lyrics-lines${synced ? '' : ' lyrics-lines-plain'}`}>
                {rows.map((row, index) => (
                  <div
                    key={`${row.lineNo}-${index}`}
                    ref={synced && index === activeIndex ? activeLineRef : null}
                    className={`lyric-row${synced && index === activeIndex ? ' lyric-line-active' : ''}`}
                    onClick={() => {
                      if (synced && row.startMs !== null) {
                        setPositionMs(row.startMs);
                      }
                    }}
                  >
                    {showOriginal ? (
                      <div className="lyric-original">
                        {synced && row.startMs !== null ? (
                          <span className="lyric-time">{formatMs(row.startMs)}</span>
                        ) : null}
                        <span className="lyric-text">{row.original}</span>
                      </div>
                    ) : null}
                    {showTranslation && translation?.available ? (
                      <div className="lyric-translation">
                        {row.translation ?? (row.translationMissing ? '（此行未翻译）' : '')}
                      </div>
                    ) : null}
                    {showTransliteration && transliteration?.available ? (
                      <div className="lyric-transliteration">
                        {row.transliteration ?? (row.transliterationMissing ? '（此行未音译）' : '')}
                      </div>
                    ) : null}
                  </div>
                ))}
              </div>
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
