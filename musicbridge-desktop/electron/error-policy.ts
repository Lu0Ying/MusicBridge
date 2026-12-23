/**
 * M7 桌面端错误展示策略（纯逻辑，可在 Node 测试运行器直接验证）。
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

export interface AiDraftGateInput {
  enabled: boolean;
  providerReady: boolean;
  generating: boolean;
  theme: string;
  targetLanguage: string;
}

/** AI 草稿生成入口门禁：默认关闭；未配置 Provider、正在生成或输入不完整时不可点击 */
export function canGenerateAiDraft(input: AiDraftGateInput): { ok: boolean; reason: string | null } {
  if (!input.enabled) {
    return { ok: false, reason: 'AI_FEATURE_DISABLED' };
  }
  if (!input.providerReady) {
    return { ok: false, reason: 'AI_PROVIDER_NOT_CONFIGURED' };
  }
  if (input.generating) {
    return { ok: false, reason: 'AI_GENERATION_IN_PROGRESS' };
  }
  if (!input.theme.trim() || !input.targetLanguage.trim()) {
    return { ok: false, reason: 'AI_INPUT_INVALID' };
  }
  return { ok: true, reason: null };
}

export function draftStatusLabel(status: string): string {
  if (status === 'EDITED') {
    return 'AI 草稿（已编辑）';
  }
  if (status === 'DRAFT') {
    return 'AI 草稿（未确认）';
  }
  return 'AI 草稿';
}

export function draftTypeLabel(type: string): string {
  return type === 'AI_DRAFT' ? 'AI 草稿' : '非 AI 草稿';
}
