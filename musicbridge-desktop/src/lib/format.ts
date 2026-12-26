import type { LibraryRelease, ProbeResult, RecognitionStatus, RuntimeStatus } from '../types';

/** 轮询上限：与 App 内既有有界轮询策略保持一致 */
export const POLL_MAX_ATTEMPTS = 60;
export const POLL_MAX_DURATION_MS = 65000;
export const POLL_MAX_NETWORK_ERRORS = 3;

export const RECOGNITION_STATUS_LABEL: Record<RecognitionStatus, string> = {
  PENDING: '排队中',
  RUNNING: '识别中',
  SUCCEEDED: '识别成功',
  NO_MATCH: '无匹配',
  FAILED: '失败',
  CANCELLED: '已取消'
};

export const STATE_LABEL: Record<RuntimeStatus['state'], string> = {
  STARTING: '启动中',
  UP: '已就绪',
  NOT_READY: '存活但未就绪',
  DOWN: '后端未启动',
  STOPPING: '停止中'
};

export function pollDelayMs(attempt: number): number {
  if (attempt <= 2) {
    return 1000;
  }
  if (attempt <= 4) {
    return 2000;
  }
  return 3000;
}

export function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function formatDurationMs(ms: number | null): string {
  if (ms === null || ms <= 0) {
    return '—';
  }
  const totalSeconds = Math.round(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

export function formatConfidence(value: number | null): string {
  return value === null ? '—' : `${Math.round(value * 100)}%`;
}

export function formatExternalIds(ids: Record<string, string>): string {
  const entries = Object.entries(ids);
  return entries.length === 0 ? '—' : entries.map(([key, value]) => `${key}=${value}`).join(' · ');
}

export function formatAlbum(release: LibraryRelease | null): string {
  const title = release?.title?.trim();
  return title ? title : '未知专辑';
}

export function formatTime(value: string | null): string {
  if (!value) {
    return '尚未检查';
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false });
}

export function formatRemaining(ms: number | null): string {
  if (ms === null) {
    return '—';
  }
  if (ms <= 0) {
    return '已过期';
  }
  const days = Math.floor(ms / 86400000);
  const hours = Math.floor((ms % 86400000) / 3600000);
  const minutes = Math.floor((ms % 3600000) / 60000);
  if (days > 0) {
    return `${days} 天 ${hours} 小时`;
  }
  if (hours > 0) {
    return `${hours} 小时 ${minutes} 分钟`;
  }
  return `${minutes} 分钟`;
}

export function describeProbe(probe: ProbeResult | null): string {
  if (!probe) {
    return '—';
  }
  return probe.ok ? `HTTP ${probe.statusCode ?? '—'}（通过）` : `HTTP ${probe.statusCode ?? '无响应'}（未通过）`;
}

export function formatBytes(bytes: number): string {
  if (bytes <= 0) {
    return '0 字节';
  }
  return `${bytes} 字节（${(bytes / 1048576).toFixed(2)} MB）`;
}

/** 采集状态条计时（mm:ss），用于悬浮面板 */
export function formatElapsed(ms: number): string {
  const totalSeconds = Math.max(0, Math.floor(ms / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
}

/** 曲库条目来源展示：区分真实识别确认与本地音乐导入，不把本地导入显示为识别结果 */
export function formatLibrarySource(source: string | null): string {
  switch (source) {
    case 'RECOGNITION':
      return '识别确认入库';
    case 'LOCAL_IMPORT':
      return '本地音乐导入';
    case 'LOCAL':
      return '本地';
    default:
      return source && source.trim() ? source : '未知来源';
  }
}
