/**
 * 主界面播放器进度与控制的轻量外部状态：
 * 播放器在主界面底部持续存在，歌词页等页面通过订阅它跟随真实播放进度，
 * 不需要把每秒多次的 timeupdate 提升到 App 触发整棵组件树重渲染。
 */
export type PlayerProgressStatus = 'IDLE' | 'LOADING' | 'PLAYING' | 'PAUSED' | 'ENDED' | 'ERROR';

export interface PlayerProgressSnapshot {
  recordingId: string | null;
  /** LOCAL 为完整本地文件；ONLINE 为 30 秒在线试听片段，时间轴与原曲不对应 */
  kind: 'LOCAL' | 'ONLINE' | null;
  status: PlayerProgressStatus;
  currentTime: number;
  duration: number;
  message: string;
}

export interface PlayerControlHandlers {
  toggle: (() => void) | null;
  seek: ((seconds: number) => void) | null;
}

const IDLE_SNAPSHOT: PlayerProgressSnapshot = {
  recordingId: null,
  kind: null,
  status: 'IDLE',
  currentTime: 0,
  duration: 0,
  message: ''
};

let snapshot: PlayerProgressSnapshot = IDLE_SNAPSHOT;
const listeners = new Set<() => void>();
let controls: PlayerControlHandlers = { toggle: null, seek: null };

export function getPlayerProgress(): PlayerProgressSnapshot {
  return snapshot;
}

export function subscribePlayerProgress(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function publishPlayerProgress(partial: Partial<PlayerProgressSnapshot>): void {
  const next: PlayerProgressSnapshot = { ...snapshot, ...partial };
  if (
    next.recordingId === snapshot.recordingId
    && next.kind === snapshot.kind
    && next.status === snapshot.status
    && next.currentTime === snapshot.currentTime
    && next.duration === snapshot.duration
    && next.message === snapshot.message
  ) {
    return;
  }
  snapshot = next;
  for (const listener of [...listeners]) {
    listener();
  }
}

export function registerPlayerControls(next: PlayerControlHandlers): void {
  controls = {
    toggle: next.toggle ?? null,
    seek: next.seek ?? null
  };
}

export function requestPlayerToggle(): boolean {
  if (!controls.toggle) {
    return false;
  }
  controls.toggle();
  return true;
}

export function requestPlayerSeek(seconds: number): boolean {
  if (!controls.seek || !Number.isFinite(seconds)) {
    return false;
  }
  controls.seek(seconds);
  return true;
}

/** 仅当底部播放器播放同一首歌的本地完整文件且可交互时，歌词时间轴才跟随真实播放 */
export function isPlayerLinkedToRecording(
  recordingId: string,
  progress: PlayerProgressSnapshot
): boolean {
  return progress.kind === 'LOCAL'
    && progress.recordingId === recordingId
    && (progress.status === 'PLAYING' || progress.status === 'PAUSED' || progress.status === 'LOADING');
}

/** 底部播放器正在播放同一首歌的 30 秒在线试听片段（其进度与原曲歌词时间轴不对应） */
export function isOnlinePreviewActive(
  recordingId: string,
  progress: PlayerProgressSnapshot
): boolean {
  return progress.kind === 'ONLINE'
    && progress.recordingId === recordingId
    && (progress.status === 'PLAYING' || progress.status === 'PAUSED' || progress.status === 'LOADING');
}

/** 将真实播放进度或手动预览进度统一限制在歌词时间轴范围内 */
export function resolveTimelinePositionMs(
  linked: boolean,
  playerTimeSeconds: number,
  manualPositionMs: number,
  endMs: number
): number {
  const limit = Number.isFinite(endMs) && endMs > 0 ? endMs : 0;
  const raw = linked ? playerTimeSeconds * 1000 : manualPositionMs;
  if (!Number.isFinite(raw) || raw < 0) {
    return 0;
  }
  return Math.min(limit, raw);
}
