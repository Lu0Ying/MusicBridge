import { forwardRef, useCallback, useEffect, useImperativeHandle, useRef, useState } from 'react';
import type { PlaybackResolveOutcome } from '../types';
import {
  publishPlayerProgress,
  registerPlayerControls
} from '../../electron/player-store';

export type PlayerStatus = 'IDLE' | 'LOADING' | 'PLAYING' | 'PAUSED' | 'ENDED' | 'ERROR';

export interface PlayerTrack {
  recordingId: string;
  title: string;
  artists: string[];
}

export interface PlayerStateSnapshot {
  recordingId: string | null;
  status: PlayerStatus;
  message: string;
}

export interface PlayerBarHandle {
  playTrack: (track: PlayerTrack) => void;
  stop: () => void;
}

interface PlayerBarProps {
  onStateChange?: (state: PlayerStateSnapshot) => void;
}

interface CurrentTrack {
  recordingId: string;
  title: string;
  artists: string[];
  kind: 'LOCAL' | 'ONLINE';
  source: string | null;
  durationSeconds: number | null;
  fileName: string | null;
}

const VOLUME_STORAGE_KEY = 'musicbridge.player.volume';

function readStoredVolume(): number {
  try {
    const raw = window.localStorage.getItem(VOLUME_STORAGE_KEY);
    const value = raw === null ? Number.NaN : Number(raw);
    return Number.isFinite(value) && value >= 0 && value <= 1 ? value : 0.8;
  } catch {
    return 0.8;
  }
}

function formatClock(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) {
    return '0:00';
  }
  const total = Math.floor(seconds);
  const minutes = Math.floor(total / 60);
  const rest = total % 60;
  return `${minutes}:${String(rest).padStart(2, '0')}`;
}

/**
 * 主界面底部播放器：负责本地导入音频与曲库在线试听的播放控制。
 * 音频地址由主进程解析为 app:// 协议，渲染进程不接触本地绝对路径、后端地址或令牌；
 * 监听识别仍由悬浮面板负责，两者互不替代。
 */
export const PlayerBar = forwardRef<PlayerBarHandle, PlayerBarProps>(function PlayerBar(
  { onStateChange },
  ref
) {
  const audioRef = useRef<HTMLAudioElement | null>(null);
  const [current, setCurrent] = useState<CurrentTrack | null>(null);
  const [status, setStatus] = useState<PlayerStatus>('IDLE');
  const [message, setMessage] = useState('');
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [volume, setVolume] = useState<number>(() => readStoredVolume());

  const currentRef = useRef<CurrentTrack | null>(null);
  const statusRef = useRef<PlayerStatus>('IDLE');
  const volumeRef = useRef<number>(volume);
  const generationRef = useRef(0);
  const suppressErrorRef = useRef(false);

  const updateCurrent = useCallback((next: CurrentTrack | null): void => {
    currentRef.current = next;
    setCurrent(next);
  }, []);

  const updateStatus = useCallback((next: PlayerStatus): void => {
    statusRef.current = next;
    setStatus(next);
  }, []);

  const releaseAudio = useCallback((): void => {
    const audio = audioRef.current;
    if (!audio) {
      return;
    }
    suppressErrorRef.current = true;
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    suppressErrorRef.current = false;
  }, []);

  const stopAll = useCallback((): void => {
    generationRef.current += 1;
    const previous = currentRef.current;
    releaseAudio();
    if (previous) {
      void window.musicbridge.stopPlayback(previous.recordingId).catch(() => undefined);
    }
    updateCurrent(null);
    updateStatus('IDLE');
    setMessage('');
    setCurrentTime(0);
    setDuration(0);
  }, [releaseAudio, updateCurrent, updateStatus]);

  const failTrack = useCallback(
    (track: CurrentTrack | null, text: string): void => {
      const audio = audioRef.current;
      if (audio) {
        suppressErrorRef.current = true;
        audio.pause();
        audio.removeAttribute('src');
        audio.load();
        suppressErrorRef.current = false;
      }
      updateStatus('ERROR');
      setMessage(text);
      if (track) {
        void window.musicbridge.stopPlayback(track.recordingId).catch(() => undefined);
      }
    },
    [updateStatus]
  );

  const startTrack = useCallback(
    async (track: PlayerTrack): Promise<void> => {
      const audio = audioRef.current;
      if (!audio) {
        return;
      }
      const generation = generationRef.current + 1;
      generationRef.current = generation;
      const previous = currentRef.current;
      if (previous) {
        releaseAudio();
        void window.musicbridge.stopPlayback(previous.recordingId).catch(() => undefined);
      }
      setMessage('');
      setCurrentTime(0);
      setDuration(0);
      const placeholder: CurrentTrack = {
        recordingId: track.recordingId,
        title: track.title,
        artists: track.artists,
        kind: 'LOCAL',
        source: null,
        durationSeconds: null,
        fileName: null
      };
      updateCurrent(placeholder);
      updateStatus('LOADING');

      let outcome: PlaybackResolveOutcome;
      try {
        outcome = await window.musicbridge.resolvePlayback(track.recordingId);
      } catch (error) {
        if (generation !== generationRef.current) {
          return;
        }
        failTrack(
          placeholder,
          `解析播放地址失败：${error instanceof Error ? error.message : String(error)}`
        );
        return;
      }
      if (generation !== generationRef.current) {
        return;
      }
      if (!outcome.ok || !outcome.url || !outcome.kind) {
        updateCurrent({
          ...placeholder,
          fileName: outcome.fileName,
          source: outcome.source,
          durationSeconds: outcome.durationSeconds
        });
        failTrack(placeholder, outcome.message ?? '无法播放该歌曲。');
        return;
      }
      const resolved: CurrentTrack = {
        recordingId: track.recordingId,
        title: outcome.title ?? track.title,
        artists: outcome.artists.length > 0 ? outcome.artists : track.artists,
        kind: outcome.kind,
        source: outcome.source,
        durationSeconds: outcome.durationSeconds,
        fileName: outcome.fileName
      };
      updateCurrent(resolved);
      audio.volume = volumeRef.current;
      audio.src = outcome.url;
      try {
        await audio.play();
      } catch {
        if (generation !== generationRef.current) {
          return;
        }
        if (audio.getAttribute('src')) {
          failTrack(
            resolved,
            resolved.kind === 'LOCAL'
              ? `无法播放本地文件「${resolved.fileName ?? resolved.title}」，文件可能已被移动、删除或格式不受支持。`
              : '在线试听播放失败：链接可能已过期，请重新点击播放。'
          );
        }
      }
    },
    [failTrack, releaseAudio, updateCurrent, updateStatus]
  );

  const playTrack = useCallback(
    (track: PlayerTrack): void => {
      const active = currentRef.current;
      const audio = audioRef.current;
      if (!audio) {
        return;
      }
      if (active && active.recordingId === track.recordingId) {
        if (statusRef.current === 'PLAYING') {
          audio.pause();
          return;
        }
        if (statusRef.current === 'LOADING') {
          return;
        }
        if ((statusRef.current === 'PAUSED' || statusRef.current === 'ENDED') && audio.getAttribute('src')) {
          setMessage('');
          void audio.play().catch(() => {
            failTrack(active, '继续播放失败，请重新点击播放。');
          });
          return;
        }
      }
      void startTrack(track);
    },
    [failTrack, startTrack]
  );

  useImperativeHandle(
    ref,
    () => ({
      playTrack,
      stop: stopAll
    }),
    [playTrack, stopAll]
  );

  useEffect(() => {
    const audio = audioRef.current;
    if (!audio) {
      return;
    }
    audio.volume = volumeRef.current;
  }, []);

  useEffect(() => {
    const off = window.musicbridge.onPlaybackStopRequested(() => {
      stopAll();
    });
    return off;
  }, [stopAll]);

  useEffect(() => {
    onStateChange?.({
      recordingId: current?.recordingId ?? null,
      status,
      message
    });
  }, [current, status, message, onStateChange]);

  useEffect(() => {
    publishPlayerProgress({
      recordingId: current?.recordingId ?? null,
      kind: current?.kind ?? null,
      status,
      currentTime: current ? currentTime : 0,
      duration: current ? duration : 0,
      message: message || ''
    });
  }, [current, status, currentTime, duration, message]);

  useEffect(() => {
    return () => {
      generationRef.current += 1;
      const audio = audioRef.current;
      if (audio) {
        audio.pause();
        audio.removeAttribute('src');
        audio.load();
      }
      publishPlayerProgress({
        recordingId: null,
        kind: null,
        status: 'IDLE',
        currentTime: 0,
        duration: 0,
        message: ''
      });
    };
  }, []);

  const seekTo = useCallback((seconds: number): void => {
    const audio = audioRef.current;
    const active = currentRef.current;
    if (!audio || !active || !Number.isFinite(seconds)) {
      return;
    }
    const audioDuration = Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : seconds;
    const target = Math.max(0, Math.min(seconds, audioDuration));
    try {
      audio.currentTime = target;
      setCurrentTime(target);
    } catch {
      setMessage('当前音频尚不支持跳转进度。');
    }
  }, []);

  const toggleFromExternal = useCallback((): void => {
    const active = currentRef.current;
    if (!active) {
      return;
    }
    playTrack({
      recordingId: active.recordingId,
      title: active.title,
      artists: active.artists
    });
  }, [playTrack]);

  useEffect(() => {
    registerPlayerControls({ toggle: toggleFromExternal, seek: seekTo });
    return () => registerPlayerControls({ toggle: null, seek: null });
  }, [toggleFromExternal, seekTo]);

  const onLoadedMetadata = (): void => {
    const audio = audioRef.current;
    if (!audio) {
      return;
    }
    if (Number.isFinite(audio.duration) && audio.duration > 0) {
      setDuration(audio.duration);
    }
  };

  const onTimeUpdate = (): void => {
    const audio = audioRef.current;
    if (audio) {
      setCurrentTime(audio.currentTime);
    }
  };

  const onEnded = (): void => {
    const active = currentRef.current;
    releaseAudio();
    updateStatus('ENDED');
    setCurrentTime(0);
    if (active) {
      void window.musicbridge.stopPlayback(active.recordingId).catch(() => undefined);
    }
  };

  const onError = (): void => {
    const audio = audioRef.current;
    const active = currentRef.current;
    if (!audio || !active || suppressErrorRef.current || !audio.getAttribute('src')) {
      return;
    }
    failTrack(
      active,
      active.kind === 'LOCAL'
        ? `无法播放本地文件「${active.fileName ?? active.title}」，文件可能已被移动、删除或格式不受支持。`
        : '在线试听播放失败：链接可能已过期，请重新点击播放。'
    );
  };

  const onSeek = (value: number): void => {
    seekTo(value);
  };

  const onVolumeChange = (value: number): void => {
    const next = Math.max(0, Math.min(1, value));
    setVolume(next);
    volumeRef.current = next;
    if (audioRef.current) {
      audioRef.current.volume = next;
    }
    try {
      window.localStorage.setItem(VOLUME_STORAGE_KEY, String(next));
    } catch {
      // 本地存储不可用时仅保持当前会话音量
    }
  };

  const playing = status === 'PLAYING';
  const loading = status === 'LOADING';
  const subtitle = current
    ? `${current.artists.length > 0 ? current.artists.join(' / ') : '未知艺人'} · ${
      current.kind === 'LOCAL' ? '本地文件' : '在线试听'
    }`
    : '从曲库或歌曲详情点击「试听」开始播放';
  const note = ((): string => {
    if (message) {
      return message;
    }
    if (!current) {
      return '';
    }
    if (status === 'ENDED') {
      return '播放已结束，播放器已释放该歌曲的音频资源。';
    }
    if (current.kind === 'LOCAL') {
      return `直接播放已导入的本地音频${current.fileName ? `：${current.fileName}` : ''}；不经过悬浮监听面板。`;
    }
    return `在线试听为 ${current.durationSeconds ?? 30} 秒片段，由 ${current.source === 'ITUNES' ? 'iTunes' : (current.source ?? '合法来源')} 提供（provided courtesy of iTunes）；仅流式播放，不提供下载。`;
  })();
  const noteIsError = Boolean(message) && status === 'ERROR';

  return (
    <section className="player-bar" aria-label="播放器">
      <div className="player-track">
        <div className={`player-cover${playing ? ' is-playing' : ''}`} aria-hidden="true">
          {current ? (current.title.slice(0, 1) || '♪') : '♪'}
        </div>
        <div className="player-meta">
          <strong>{current ? current.title : '未在播放'}</strong>
          <span>{subtitle}</span>
        </div>
      </div>

      <div className="player-center">
        <div className="player-controls">
          <button
            type="button"
            className={`player-toggle${playing ? ' is-playing' : ''}`}
            onClick={() => {
              if (current) {
                playTrack({
                  recordingId: current.recordingId,
                  title: current.title,
                  artists: current.artists
                });
              }
            }}
            disabled={!current || loading}
            aria-label={playing ? '暂停' : '播放'}
            title={playing ? '暂停' : '播放'}
          >
            {loading ? '…' : playing ? '❚❚' : '▶'}
          </button>
          <span className="player-time">{formatClock(currentTime)}</span>
          <input
            type="range"
            className="player-progress"
            aria-label="播放进度"
            min={0}
            max={duration > 0 ? duration : 0}
            step={0.1}
            value={duration > 0 ? Math.min(currentTime, duration) : 0}
            disabled={!current || duration <= 0 || loading}
            onChange={(event) => onSeek(Number(event.target.value))}
          />
          <span className="player-time">{formatClock(duration)}</span>
          <label className="player-volume">
            <span>音量</span>
            <input
              type="range"
              aria-label="音量"
              min={0}
              max={1}
              step={0.01}
              value={volume}
              onChange={(event) => onVolumeChange(Number(event.target.value))}
            />
          </label>
        </div>
        {note ? (
          <p className={`player-note${noteIsError ? ' is-error' : ''}`} role={noteIsError ? 'alert' : 'status'}>
            {note}
          </p>
        ) : null}
      </div>

      <audio
        ref={audioRef}
        className="player-audio"
        preload="metadata"
        onLoadedMetadata={onLoadedMetadata}
        onDurationChange={onLoadedMetadata}
        onTimeUpdate={onTimeUpdate}
        onPlaying={() => {
          updateStatus('PLAYING');
          setMessage('');
        }}
        onPause={() => {
          if (statusRef.current === 'PLAYING') {
            updateStatus('PAUSED');
          }
        }}
        onEnded={onEnded}
        onError={onError}
      />
    </section>
  );
});
