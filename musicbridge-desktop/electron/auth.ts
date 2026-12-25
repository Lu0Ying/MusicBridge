import type { ConfigStore } from './config';

/** 本机单用户模式：启动即已认证，不需要账号密码与登录会话 */
export const LOCAL_USER_ID = 'local-user';
export const LOCAL_ACCESS_TOKEN = 'local-device';

export interface AuthPublicStatus {
  authenticated: boolean;
  userId: string | null;
  expiresAt: string | null;
  expiresInMs: number | null;
  expiringSoon: boolean;
  encryptionAvailable: boolean;
  persistence: 'encrypted' | 'memory';
  message: string;
}

export interface AuthError {
  kind: string;
  message: string;
}

export interface ApiResult {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  data: unknown;
  error: AuthError | null;
  unauthorized: boolean;
}

/** 业务请求白名单：按方法与路径精确匹配，响应字段在返回渲染进程前再投影一次 */
const ALLOWED_ROUTES: Array<{
  method: string;
  path: string;
  project: (body: unknown) => unknown;
}> = [
  {
    method: 'GET',
    path: '/api/v1/auth/me',
    project: (body) => {
      const parsed = body as { userId?: unknown; expiresAt?: unknown } | null;
      return {
        userId: typeof parsed?.userId === 'string' ? parsed.userId : null,
        expiresAt: typeof parsed?.expiresAt === 'string' ? parsed.expiresAt : null
      };
    }
  },
  {
    // 只投影「是否已启用 / 是否缺配置」等公开字段，不含任何密钥内容
    method: 'GET',
    path: '/api/v1/admin/providers',
    project: (body) => {
      const list = Array.isArray(body) ? body : [];
      return list.map((raw) => {
        const item = (raw ?? {}) as Record<string, unknown>;
        const missing = Array.isArray(item.missingConfigItems)
          ? item.missingConfigItems.filter((value): value is string => typeof value === 'string')
          : [];
        return {
          providerId: typeof item.providerId === 'string' ? item.providerId : 'unknown',
          capability: typeof item.capability === 'string' ? item.capability : 'UNKNOWN',
          enabled: item.enabled === true,
          configReady: item.configReady === true,
          missingConfigItems: missing,
          runtimeDisabled: item.runtimeDisabled === true,
          runtimeDisableReason:
            typeof item.runtimeDisableReason === 'string' ? item.runtimeDisableReason : null
        };
      });
    }
  }
];

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function classifyNetworkError(error: unknown): AuthError {
  if (error instanceof Error) {
    if (error.name === 'AbortError' || error.name === 'TimeoutError') {
      return { kind: 'TIMEOUT', message: '请求超时' };
    }
    const code = (error as Error & { cause?: { code?: string } }).cause?.code ?? '';
    if (code === 'ECONNREFUSED') {
      return { kind: 'CONNECTION_REFUSED', message: '连接被拒绝：后端可能尚未启动' };
    }
    return { kind: 'REQUEST_FAILED', message: error.message };
  }
  return { kind: 'UNKNOWN', message: String(error) };
}

/**
 * 本机单用户请求入口：不再维护登录态与会话文件。
 * 仅保留业务请求的白名单转发与统一错误格式，供各主进程模块复用。
 */
export class AuthManager {
  constructor(
    private readonly store: ConfigStore,
    private readonly log: (message: string) => void
  ) {}

  getStatus(): AuthPublicStatus {
    return {
      authenticated: true,
      userId: LOCAL_USER_ID,
      expiresAt: null,
      expiresInMs: null,
      expiringSoon: false,
      encryptionAvailable: false,
      persistence: 'memory',
      message: '本机单用户模式（无需登录）'
    };
  }

  /** 业务模块沿用 Bearer 头；后端在回环地址本地模式下直接按本机用户处理 */
  getAccessToken(): string {
    return LOCAL_ACCESS_TOKEN;
  }

  invalidateSession(reason: string): void {
    this.log(`本机模式忽略会话失效事件：${reason}`);
  }

  async request(method: string, path: string): Promise<ApiResult> {
    const route = ALLOWED_ROUTES.find((item) => item.method === method && item.path === path);
    if (!route) {
      return {
        ok: false,
        statusCode: null,
        durationMs: 0,
        data: null,
        error: { kind: 'NOT_ALLOWED', message: `请求不在白名单内：${method} ${path}` },
        unauthorized: false
      };
    }

    const config = this.store.get();
    const startedAt = Date.now();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), config.requestTimeoutMs);
    try {
      const response = await fetch(`${config.apiBaseUrl}${route.path}`, {
        method: route.method,
        signal: controller.signal,
        headers: { Authorization: `Bearer ${LOCAL_ACCESS_TOKEN}`, Accept: 'application/json' }
      });
      const text = await response.text();
      const durationMs = Date.now() - startedAt;
      const body = parseJson(text);
      if (!response.ok) {
        const errorBody = body as { code?: unknown; message?: unknown } | null;
        return {
          ok: false,
          statusCode: response.status,
          durationMs,
          data: null,
          error: {
            kind: typeof errorBody?.code === 'string' ? errorBody.code : `HTTP_${response.status}`,
            message:
              typeof errorBody?.message === 'string'
                ? errorBody.message
                : `请求失败（HTTP ${response.status}）`
          },
          unauthorized: response.status === 401
        };
      }
      return {
        ok: true,
        statusCode: response.status,
        durationMs,
        data: route.project(body),
        error: null,
        unauthorized: false
      };
    } catch (error) {
      return {
        ok: false,
        statusCode: null,
        durationMs: Date.now() - startedAt,
        data: null,
        error: classifyNetworkError(error),
        unauthorized: false
      };
    } finally {
      clearTimeout(timer);
    }
  }
}
