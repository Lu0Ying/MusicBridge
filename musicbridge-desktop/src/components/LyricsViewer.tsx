import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import type { LyricsVariantView, LyricsView } from '../types';
import { findActiveLyricIndex, lyricsTimelineEndMs } from '../../electron/lyrics-timeline';
import {
  getPlayerProgress,
  isOnlinePreviewActive,
  isPlayerLinkedToRecording,
  requestPlayerSeek,
  requestPlayerToggle,
  resolveTimelinePositionMs,
  subscribePlayerProgress
} from '../../electron/player-store';
import { ErrorNotice } from './ErrorNotice';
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
  /** 嵌入主界面「歌词」页面时使用页面布局而不是弹层 */
  embedded?: boolean;
}

function formatMs(ms: number): string {
  const totalSeconds = Math.max(0, Math.round(ms / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

/** 歌词查看弹层：原文/翻译/音译逐行对照 + 时间轴同步高亮（复用 M4 时间轴控制） */
export function LyricsViewer(props: LyricsViewerProps): JSX.Element {
  const { recordingId, title, durationMs, onClose, embedded = false } = props;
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
  const [lyricsOutcomeError, setLyricsOutcomeError] = useState<import('../types').AuthError | null>(null);
  const [translationOutcomeError, setTranslationOutcomeError] = useState<import('../types').AuthError | null>(null);
  const [transliterationOutcomeError, setTransliterationOutcomeError] = useState<import('../types').AuthError | null>(null);
  const activeLineRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError('');
    setLyricsOutcomeError(null);
    setTranslationOutcomeError(null);
    setTransliterationOutcomeError(null);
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
          setLyricsOutcomeError(outcome.error ?? { kind: 'UNKNOWN', message: '未知错误' });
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
  const playerProgress = useSyncExternalStore(
    subscribePlayerProgress,
    getPlayerProgress,
    getPlayerProgress
  );
  const playerLinked = isPlayerLinkedToRecording(recordingId, playerProgress);
  const previewActive = isOnlinePreviewActive(recordingId, playerProgress);
  const playerPlaying = playerLinked && playerProgress.status === 'PLAYING';
  const effectivePositionMs = resolveTimelinePositionMs(
    playerLinked,
    playerProgress.currentTime,
    positionMs,
    endMs
  );
  const activeIndex = findActiveLyricIndex(originalLines, effectivePositionMs);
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

  // 底部播放器正在播放同一首歌时，歌词跟随真实音频进度；否则保留手动时间轴预览。
  useEffect(() => {
    if (playerLinked) {
      setPlaying(false);
    }
  }, [playerLinked]);

  useEffect(() => {
    if (playerLinked || !playing || !synced || endMs <= 0) {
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
  }, [playerLinked, playing, synced, endMs]);

  useEffect(() => {
    if (!playerLinked && playing && endMs > 0 && positionMs >= endMs) {
      setPlaying(false);
    }
  }, [playerLinked, playing, positionMs, endMs]);

  useEffect(() => {
    activeLineRef.current?.scrollIntoView({ block: 'nearest' });
  }, [activeIndex]);

  function handleTimelineToggle(): void {
    if (playerLinked && requestPlayerToggle()) {
      return;
    }
    if (!playing && positionMs >= endMs) {
      setPositionMs(0);
    }
    setPlaying((value) => !value);
  }

  function handleTimelineSeek(valueMs: number): void {
    if (playerLinked && requestPlayerSeek(valueMs / 1000)) {
      return;
    }
    setPositionMs(valueMs);
  }

  function seekToLyricLine(startMs: number): void {
    if (playerLinked && requestPlayerSeek(startMs / 1000)) {
      return;
    }
    setPositionMs(startMs);
  }

  async function handleTranslate(): Promise<void> {
    if (translationLoading) {
      return;
    }
    setTranslationLoading(true);
    setTranslationError('');
    setTranslationOutcomeError(null);
    try {
      const outcome = await window.musicbridge.translateLyrics(recordingId);
      if (!outcome.ok || !outcome.variant) {
        setTranslationOutcomeError(outcome.error ?? { kind: 'UNKNOWN', message: '未知错误' });
        return;
      }
      setTranslation(outcome.variant);
      if (outcome.variant.available) {
        setShowTranslation(true);
      }
    } catch (err) {
      setTranslationOutcomeError({
        kind: 'TRANSLATION_FAILED', message: err instanceof Error ? err.message : String(err), retryable: true
      });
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
    setTransliterationOutcomeError(null);
    try {
      const outcome = await window.musicbridge.transliterateLyrics(recordingId);
      if (!outcome.ok || !outcome.variant) {
        setTransliterationOutcomeError(outcome.error ?? { kind: 'UNKNOWN', message: '未知错误' });
        return;
      }
      setTransliteration(outcome.variant);
      if (outcome.variant.available) {
        setShowTransliteration(true);
      }
    } catch (err) {
      setTransliterationOutcomeError({
        kind: 'TRANSLITERATION_FAILED', message: err instanceof Error ? err.message : String(err), retryable: true
      });
    } finally {
      setTransliterationLoading(false);
    }
  }

  return (
    <div
      className={embedded ? 'lyrics-page' : 'detail-overlay'}
      role={embedded ? undefined : 'presentation'}
      onClick={embedded ? undefined : onClose}
    >
      <div
        className={embedded ? 'lyrics-panel lyrics-panel-embedded' : 'detail-panel lyrics-panel'}
        role={embedded ? undefined : 'dialog'}
        aria-modal={embedded ? undefined : 'true'}
        aria-label="歌词"
        onClick={(event) => event.stopPropagation()}
      >
        <header className={embedded ? 'detail-head lyrics-page-head' : 'detail-head'}>
          <div>
            <h3>{title ?? '歌词'}</h3>
            <p className="hint">原文、翻译、音译与时间轴同步</p>
          </div>
          <button type="button" className="detail-close" onClick={onClose}>
            {embedded ? '关闭当前歌曲' : '关闭'}
          </button>
        </header>

        {loading ? <p className="skipped">歌词加载中…</p> : null}
        {error ? <ErrorNotice error={{ kind: 'REQUEST_FAILED', message: error, retryable: true }} /> : null}
        {lyricsOutcomeError ? (
          <ErrorNotice
            error={lyricsOutcomeError}
            prefix="歌词加载失败"
            onRetry={() => setRetryKey((value) => value + 1)}
          />
        ) : null}

        {!loading && !error && !lyricsOutcomeError && lyrics && !lyrics.available ? (
          <div>
            {lyrics.error ? (
              <ErrorNotice
                error={lyrics.error}
                prefix="歌词不可用"
                onRetry={lyrics.error.retryable ? () => setRetryKey((value) => value + 1) : undefined}
              />
            ) : (
              <>
                <p className="skipped">
                  {lyricUnavailableMessage(lyrics.reason, lyrics.detail, lyrics.retryAfterSeconds)}
                </p>
                {lyrics.reason !== 'NO_LYRICS' ? (
                  <button type="button" onClick={() => setRetryKey((value) => value + 1)}>
                    重试
                  </button>
                ) : null}
              </>
            )}
          </div>
        ) : null}

        {!loading && !error && lyrics?.available ? (
          <>
            <p className="hint">
              原文来源：{lyrics.source ?? '未知'} ·{' '}
              {synced ? '时间轴歌词' : '普通歌词（无时间轴）'}
              {lyrics.language ? ` · 语言 ${lyrics.language}` : ''}
            </p>
            {lyrics.persistenceError ? (
              <ErrorNotice error={lyrics.persistenceError} prefix="本地保存提示" />
            ) : null}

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
            {translationOutcomeError ? (
              <ErrorNotice
                error={translationOutcomeError}
                prefix="翻译请求失败"
                onRetry={translationOutcomeError.retryable ? () => void handleTranslate() : undefined}
              />
            ) : null}
            {translation && !translation.available ? (
              translation.error ? (
                <ErrorNotice
                  error={translation.error}
                  prefix="翻译不可用"
                  onRetry={translation.error.retryable ? () => void handleTranslate() : undefined}
                />
              ) : (
                <p className="failure">
                  翻译不可用：{lyricUnavailableMessage(translation.reason, translation.detail, translation.retryAfterSeconds)}
                </p>
              )
            ) : null}
            {translation?.available ? <p className="hint">{lyricVariantSummary(translation)}</p> : null}
            {translation?.persistenceError ? (
              <ErrorNotice error={translation.persistenceError} prefix="翻译保存提示" />
            ) : null}

            {transliterationLoading ? <p className="skipped">正在请求音译…</p> : null}
            {transliterationError ? <p className="failure">{transliterationError}</p> : null}
            {transliterationOutcomeError ? (
              <ErrorNotice
                error={transliterationOutcomeError}
                prefix="音译请求失败"
                onRetry={transliterationOutcomeError.retryable ? () => void handleTransliterate() : undefined}
              />
            ) : null}
            {transliteration && !transliteration.available ? (
              transliteration.error ? (
                <ErrorNotice
                  error={transliteration.error}
                  prefix="音译不可用"
                  onRetry={transliteration.error.retryable ? () => void handleTransliterate() : undefined}
                />
              ) : (
                <p className="failure">
                  音译不可用：
                  {lyricUnavailableMessage(transliteration.reason, transliteration.detail, transliteration.retryAfterSeconds)}
                </p>
              )
            ) : null}
            {transliteration?.available ? <p className="hint">{lyricVariantSummary(transliteration)}</p> : null}
            {transliteration?.persistenceError ? (
              <ErrorNotice error={transliteration.persistenceError} prefix="音译保存提示" />
            ) : null}

            {synced ? (
              <>
                <div className="lyrics-controls">
                  <button
                    type="button"
                    disabled={previewActive || (playerLinked && playerProgress.status === 'LOADING')}
                    onClick={handleTimelineToggle}
                  >
                    {playerLinked
                      ? playerPlaying ? '暂停播放' : '继续播放'
                      : playing ? '暂停时间轴' : '播放时间轴'}
                  </button>
                  <input
                    type="range"
                    min={0}
                    max={endMs}
                    step={100}
                    disabled={playerLinked && playerProgress.status === 'LOADING'}
                    value={Math.min(effectivePositionMs, endMs)}
                    onChange={(event) => handleTimelineSeek(Number(event.target.value))}
                    aria-label="歌词时间轴进度"
                  />
                  <span className="hint">
                    {formatMs(effectivePositionMs)} / {formatMs(endMs)}
                  </span>
                </div>
                <p className="hint">
                  {previewActive
                    ? '当前播放的是 iTunes 30 秒试听片段，与完整歌曲的歌词时间轴不对应；自动同步与点击跳转仅在播放本地文件时生效。'
                    : playerLinked
                      ? '歌词时间轴已与底部播放器同步：播放/暂停、拖动进度或点击歌词行都会作用于当前播放。'
                      : '播放该歌曲时，歌词会自动跟随底部播放器进度；也可以先用时间轴预览同步效果（可拖动或点击歌词行跳转）。'}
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
                        seekToLyricLine(row.startMs);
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
