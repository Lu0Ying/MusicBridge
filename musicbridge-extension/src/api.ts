import type { ApiOutcome, ContextPayload, ExtensionConfig, StorageLike, WebContextPage, WebContextView } from './types';

export const DEFAULT_CONFIG: ExtensionConfig = {
  apiBaseUrl: 'http://127.0.0.1:18080',
  token: ''
};

const CONFIG_KEY = 'musicbridge_config';
const REQUEST_TIMEOUT_MS = 8000;

export function normalizeConfig(raw: unknown): ExtensionConfig {
  const record = typeof raw === 'object' && raw !== null ? raw as Record<string, unknown> : {};
  const apiBaseUrl = typeof record.apiBaseUrl === 'string' && record.apiBaseUrl.trim()
    ? record.apiBaseUrl.trim().replace(/\/+$/, '')
    : DEFAULT_CONFIG.apiBaseUrl;
  const token = typeof record.token === 'string' ? record.token.trim() : '';
  return { apiBaseUrl, token };
}

export function validateConfigForSave(config: ExtensionConfig): string | null {
  try {
    const parsed = new URL(config.apiBaseUrl);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      return '后端地址仅支持 http/https';
    }
    const host = parsed.hostname.toLowerCase();
    if (host !== '127.0.0.1' && host !== 'localhost') {
      return '扩展只连接本机后端（127.0.0.1 或 localhost）';
    }
    if (parsed.username || parsed.password) {
      return '后端地址不能包含凭据';
    }
  } catch {
    return '后端地址不是合法 URL';
  }
  if (!config.token) {
    return '请填写桌面端显示的扩展配对令牌';
  }
  return null;
}

/** 每次调用都从 storage 读取配置，不依赖 Service Worker 内存状态（休眠后可恢复） */
export async function loadConfig(storage: StorageLike): Promise<ExtensionConfig> {
  const stored = await storage.get([CONFIG_KEY]);
  return normalizeConfig(stored[CONFIG_KEY]);
}

export async function saveConfig(storage: StorageLike, config: ExtensionConfig): Promise<ExtensionConfig> {
  const normalized = normalizeConfig(config);
  await storage.set({ [CONFIG_KEY]: normalized });
  return normalized;
}

async function request<T>(
  config: ExtensionConfig,
  fetchImpl: typeof fetch,
  method: string,
  path: string,
  payload?: unknown
): Promise<ApiOutcome<T>> {
  if (!config.token) {
    return {
      ok: false, statusCode: null, data: null,
      error: { code: 'PAIRING_REQUIRED', message: '尚未填写扩展配对令牌，请在扩展设置中复制桌面端的配对令牌' }
    };
  }
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  try {
    const headers: Record<string, string> = {
      Accept: 'application/json',
      'X-MusicBridge-Extension-Token': config.token
    };
    if (payload !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    const response = await fetchImpl(`${config.apiBaseUrl}${path}`, {
      method,
      headers,
      body: payload === undefined ? undefined : JSON.stringify(payload),
      signal: controller.signal
    });
    const text = await response.text();
    let body: unknown = null;
    try {
      body = text ? JSON.parse(text) : null;
    } catch {
      body = null;
    }
    if (!response.ok) {
      const record = typeof body === 'object' && body !== null ? body as Record<string, unknown> : {};
      const code = typeof record.code === 'string' ? record.code : `HTTP_${response.status}`;
      const message = response.status === 401
        ? '配对令牌无效或已重置，请从桌面端重新复制'
        : typeof record.message === 'string' && record.message
          ? record.message
          : `后端返回 HTTP ${response.status}`;
      return { ok: false, statusCode: response.status, data: null, error: { code, message } };
    }
    return { ok: true, statusCode: response.status, data: body as T, error: null };
  } catch (error) {
    const name = error instanceof Error ? error.name : '';
    if (name === 'AbortError' || name === 'TimeoutError') {
      return {
        ok: false, statusCode: null, data: null,
        error: { code: 'TIMEOUT', message: '连接 MusicBridge 后端超时，请确认桌面端已启动' }
      };
    }
    const cause = error instanceof Error
      ? (error as Error & { cause?: { code?: string } }).cause
      : undefined;
    const detail = cause?.code === 'ECONNREFUSED'
      ? '连接被拒绝：请先启动 MusicBridge 桌面端/本机后端'
      : error instanceof Error ? error.message : String(error);
    return {
      ok: false, statusCode: null, data: null,
      error: { code: 'CONNECTION_FAILED', message: `无法连接桌面端：${detail}` }
    };
  } finally {
    clearTimeout(timer);
  }
}

export interface ExtensionStatus {
  connected: boolean;
  userId: string;
  serverTime: string;
  contextCount: number;
}

export async function fetchStatus(
  config: ExtensionConfig, fetchImpl: typeof fetch = fetch
): Promise<ApiOutcome<ExtensionStatus>> {
  return request<ExtensionStatus>(config, fetchImpl, 'GET', '/api/v1/extension/status');
}

export async function submitContext(
  config: ExtensionConfig, fetchImpl: typeof fetch, payload: ContextPayload
): Promise<ApiOutcome<{ context: WebContextView; deduplicated: boolean }>> {
  return request(config, fetchImpl, 'POST', '/api/v1/extension/contexts', payload);
}

export async function fetchContexts(
  config: ExtensionConfig, fetchImpl: typeof fetch = fetch
): Promise<ApiOutcome<WebContextPage>> {
  return request<WebContextPage>(config, fetchImpl, 'GET', '/api/v1/extension/contexts?page=0&size=20');
}

export async function updateFavorite(
  config: ExtensionConfig, fetchImpl: typeof fetch, contextId: string, favorite: boolean
): Promise<ApiOutcome<WebContextView>> {
  return request<WebContextView>(config, fetchImpl, favorite ? 'PUT' : 'DELETE',
    `/api/v1/extension/contexts/${encodeURIComponent(contextId)}/favorite`);
}
