import {
  fetchContexts,
  fetchStatus,
  loadConfig,
  saveConfig,
  submitContext,
  updateFavorite,
  validateConfigForSave
} from './api.js';
import type { ContextPayload, StorageLike } from './types.js';

export interface BackgroundDeps {
  storage: StorageLike;
  fetchImpl: typeof fetch;
}

export type BackgroundMessage =
  | { type: 'GET_STATUS' }
  | { type: 'GET_SETTINGS' }
  | { type: 'SAVE_SETTINGS'; config: { apiBaseUrl?: unknown; token?: unknown } }
  | { type: 'SEND_CONTEXT'; payload: ContextPayload }
  | { type: 'LIST_CONTEXTS' }
  | { type: 'SET_FAVORITE'; contextId: string; favorite: boolean };

const SUPPORTED_MESSAGES = new Set([
  'GET_STATUS', 'GET_SETTINGS', 'SAVE_SETTINGS', 'SEND_CONTEXT', 'LIST_CONTEXTS', 'SET_FAVORITE'
]);

function isPayload(value: unknown): value is ContextPayload {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const record = value as Record<string, unknown>;
  return typeof record.clientContextId === 'string'
    && typeof record.pageTitle === 'string'
    && typeof record.pageUrl === 'string'
    && (record.videoTitle === null || typeof record.videoTitle === 'string')
    && (record.playbackPositionMs === null || typeof record.playbackPositionMs === 'number')
    && typeof record.capturedAt === 'string';
}

/**
 * Service Worker 消息处理：每次请求都从 storage 重新读取配置，
 * 不保存任何跨消息内存状态，休眠唤醒后行为一致。
 */
export function createMessageHandler(deps: BackgroundDeps) {
  return async function handleMessage(message: unknown): Promise<unknown> {
    if (typeof message !== 'object' || message === null) {
      return { ok: false, code: 'INVALID_MESSAGE', message: '无法识别的扩展消息' };
    }
    const record = message as Record<string, unknown>;
    const type = typeof record.type === 'string' ? record.type : '';
    if (!SUPPORTED_MESSAGES.has(type)) {
      return { ok: false, code: 'UNSUPPORTED_MESSAGE', message: `不支持的消息类型：${type || '空'}` };
    }

    if (type === 'GET_SETTINGS') {
      const config = await loadConfig(deps.storage);
      return { ok: true, config };
    }
    if (type === 'SAVE_SETTINGS') {
      const raw = record.config as Record<string, unknown> | undefined;
      const candidate = {
        apiBaseUrl: typeof raw?.apiBaseUrl === 'string' ? raw.apiBaseUrl : '',
        token: typeof raw?.token === 'string' ? raw.token : ''
      };
      const validation = validateConfigForSave(candidate);
      if (validation) {
        return { ok: false, code: 'VALIDATION_FAILED', message: validation };
      }
      const config = await saveConfig(deps.storage, { apiBaseUrl: candidate.apiBaseUrl, token: candidate.token });
      return { ok: true, config };
    }
    if (type === 'GET_STATUS') {
      const config = await loadConfig(deps.storage);
      const outcome = await fetchStatus(config, deps.fetchImpl);
      return {
        ok: outcome.ok,
        statusCode: outcome.statusCode,
        data: outcome.data,
        error: outcome.error,
        code: outcome.error?.code ?? null,
        message: outcome.ok ? '已连接 MusicBridge 桌面端' : outcome.error?.message ?? '连接失败'
      };
    }
    if (type === 'SEND_CONTEXT') {
      if (!isPayload(record.payload)) {
        return { ok: false, code: 'VALIDATION_FAILED', message: '网页上下文参数不完整或类型非法' };
      }
      const config = await loadConfig(deps.storage);
      const outcome = await submitContext(config, deps.fetchImpl, record.payload);
      return {
        ok: outcome.ok,
        statusCode: outcome.statusCode,
        data: outcome.data,
        error: outcome.error,
        code: outcome.error?.code ?? null,
        message: outcome.ok
          ? outcome.data?.deduplicated ? '发送成功（重复发送已幂等复用已有记录）' : '已发送到 MusicBridge'
          : outcome.error?.message ?? '发送失败'
      };
    }
    if (type === 'LIST_CONTEXTS') {
      const config = await loadConfig(deps.storage);
      const outcome = await fetchContexts(config, deps.fetchImpl);
      return {
        ok: outcome.ok,
        statusCode: outcome.statusCode,
        data: outcome.data,
        error: outcome.error,
        code: outcome.error?.code ?? null,
        message: outcome.ok ? '已读取网页上下文' : outcome.error?.message ?? '读取失败'
      };
    }
    // SET_FAVORITE
    if (typeof record.contextId !== 'string' || typeof record.favorite !== 'boolean') {
      return { ok: false, code: 'VALIDATION_FAILED', message: '收藏参数非法' };
    }
    const config = await loadConfig(deps.storage);
    const outcome = await updateFavorite(config, deps.fetchImpl, record.contextId, record.favorite);
    return {
      ok: outcome.ok,
      statusCode: outcome.statusCode,
      data: outcome.data,
      error: outcome.error,
      code: outcome.error?.code ?? null,
      message: outcome.ok ? (record.favorite ? '已收藏关联网页对应的曲目' : '已取消收藏') : outcome.error?.message ?? '收藏失败'
    };
  };
}
