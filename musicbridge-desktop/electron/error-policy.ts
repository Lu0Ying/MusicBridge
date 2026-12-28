/**
 * 桌面端错误展示策略（纯逻辑，可在 Node 测试运行器直接验证）。
 * 渲染端与主进程共用同一套 retryable/文案判断，避免只隐藏按钮而没有统一语义。
 */
export interface PolicyError {
  kind?: string;
  code?: string;
  message?: string;
  retryable?: boolean;
  source?: string | null;
  timestamp?: string | null;
}

export function errorCodeOf(error: PolicyError | null | undefined): string {
  return error?.code ?? error?.kind ?? 'UNKNOWN_ERROR';
}

export function isRetryableError(error: PolicyError | null | undefined): boolean {
  return error?.retryable === true;
}

/** 仅当错误可重试且存在重试操作时才展示重试入口 */
export function shouldShowRetry(error: PolicyError | null | undefined, hasRetryHandler: boolean): boolean {
  return hasRetryHandler && isRetryableError(error);
}

export function describeUserError(error: PolicyError | null | undefined, prefix?: string): string {
  if (!error) {
    return prefix ? `${prefix}：未知错误` : '操作失败，请稍后重试';
  }
  const code = errorCodeOf(error);
  const message = error.message && error.message.trim() ? error.message : '操作失败，请稍后重试';
  const retry = isRetryableError(error) ? '可重试' : '不可重试';
  return `${prefix ? `${prefix}：` : ''}${message}（${code} · ${retry}）`;
}
