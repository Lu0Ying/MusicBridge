import { createReadStream, existsSync, statSync } from 'node:fs';
import { Readable } from 'node:stream';
import { ConfigStore } from './config';
import type { AuthManager } from './auth';
import { LocalMusicStore } from './local-music-store';
import type { LocalFileRecord } from './local-music-policy';

/**
 * 主界面播放器的自定义协议地址。
 * 与识别面板试听共用 `app://` 协议（该协议已声明 standard/secure/stream），
 * 通过 host 区分：本地文件直读与曲库在线试听转发。
 * 渲染进程只拿到 `app://` 地址，绝对路径、后端地址与 Bearer 令牌都留在主进程。
 */
export const LOCAL_PLAYBACK_HOST = 'musicbridge-local';
export const ONLINE_PLAYBACK_HOST = 'musicbridge-playback';

const UUID_PATTERN =
  /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
const STREAM_PASSTHROUGH_HEADERS = [
  'content-type',
  'content-length',
  'content-range',
  'accept-ranges'
];
const LOCAL_CONTENT_TYPES: Record<string, string> = {
  mp3: 'audio/mpeg',
  m4a: 'audio/mp4',
  wav: 'audio/wav',
  flac: 'audio/flac',
  ogg: 'audio/ogg'
};
const DEFAULT_DESCRIPTOR_TTL_MS = 15 * 60 * 1000;

export interface PlaybackResolveOutcome {
  ok: boolean;
  kind: 'LOCAL' | 'ONLINE' | null;
  url: string | null;
  title: string | null;
  artists: string[];
  durationMs: number | null;
  fileName: string | null;
  format: string | null;
  source: string | null;
  region: string | null;
  durationSeconds: number | null;
  license: string | null;
  downloadAllowed: boolean;
  errorCode: string | null;
  message: string | null;
  retryable: boolean;
}

interface OnlineDescriptor {
  streamPath: string;
  expiresAtMs: number;
}

interface ActiveStream {
  recordingId: string;
  controller: AbortController;
}

type SendResult =
  | { kind: 'network'; message: string }
  | { kind: 'response'; statusCode: number; text: string };

function emptyOutcome(overrides: Partial<PlaybackResolveOutcome>): PlaybackResolveOutcome {
  return {
    ok: false,
    kind: null,
    url: null,
    title: null,
    artists: [],
    durationMs: null,
    fileName: null,
    format: null,
    source: null,
    region: null,
    durationSeconds: null,
    license: null,
    downloadAllowed: false,
    errorCode: null,
    message: null,
    retryable: false,
    ...overrides
  };
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : null;
}

function buildProtocolUrl(host: string, recordingId: string): string {
  return `app://${host}/${recordingId}?v=${Date.now()}`;
}

function parseProtocolRecordingId(rawUrl: string, host: string): string | null {
  let parsed: URL;
  try {
    parsed = new URL(rawUrl);
  } catch {
    return null;
  }
  if (parsed.protocol !== 'app:' || parsed.hostname !== host) {
    return null;
  }
  const recordingId = parsed.pathname.replace(/^\//, '');
  return UUID_PATTERN.test(recordingId) ? recordingId : null;
}

function sanitizeStreamPath(value: unknown): string | null {
  if (typeof value !== 'string') {
    return null;
  }
  const trimmed = value.trim();
  if (!trimmed.startsWith('/api/v1/')) {
    return null;
  }
  if (trimmed.includes('://') || trimmed.includes('\\') || trimmed.includes('..')) {
    return null;
  }
  return trimmed;
}

function previewReasonMessage(reason: string | null): { message: string; retryable: boolean } {
  switch (reason) {
    case 'LOCAL_FILE_ONLY':
      return {
        message: '未找到该歌曲对应的本地文件，可能已被移动或删除；可在歌曲详情中重新关联本地文件。',
        retryable: false
      };
    case 'TERMS_UNVERIFIED':
      return { message: '在线试听未启用：尚未确认试听合规条件（TERMS_UNVERIFIED）。', retryable: false };
    case 'UPSTREAM_LIMITED':
      return { message: '试听来源限流，请稍后重试。', retryable: true };
    case 'PROVIDER_UNREACHABLE':
      return { message: '试听来源暂时不可用，请稍后重试。', retryable: true };
    case 'NO_PREVIEW_FOUND':
    case 'REGION_NOT_SUPPORTED':
    case 'NO_PROVIDER_RESULT':
      return { message: '该歌曲没有可用的在线试听地址。', retryable: false };
    default:
      return { message: '该歌曲暂无可用的在线试听。', retryable: false };
  }
}

function normalizeRange(header: string | null, size: number): { start: number; end: number } | 'invalid' | null {
  if (!header) {
    return null;
  }
  const match = /^bytes=(\d*)-(\d*)$/.exec(header.trim());
  if (!match) {
    return 'invalid';
  }
  const [, rawStart, rawEnd] = match;
  if (!rawStart && !rawEnd) {
    return 'invalid';
  }
  let start: number;
  let end: number;
  if (!rawStart) {
    const suffixLength = Number(rawEnd);
    if (!Number.isFinite(suffixLength) || suffixLength <= 0) {
      return 'invalid';
    }
    start = Math.max(0, size - suffixLength);
    end = size - 1;
  } else {
    start = Number(rawStart);
    end = rawEnd ? Number(rawEnd) : size - 1;
  }
  if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start > end || start >= size) {
    return 'invalid';
  }
  return { start, end: Math.min(end, size - 1) };
}

/**
 * 主界面播放器的主进程控制器。
 *
 * 职责边界：
 * 1. 本地歌曲：按 recordingId 从本机索引找已导入文件，通过本地协议按 Range 读取；
 *    文件被移动/删除时返回明确的 LOCAL_FILE_MISSING，不静默失败。
 * 2. 在线歌曲：调用后端曲库试听端点（复用合规开关与 Provider），只转发 app:// 地址，
 *    真实流地址与令牌留在主进程；本地导入歌曲不会走在线试听。
 * 3. 任何时刻最多保留一路在线试听流；切换歌曲/停止/退出时先中止旧流。
 */
export class PlaybackController {
  private readonly descriptors = new Map<string, OnlineDescriptor>();
  private active: ActiveStream | null = null;

  constructor(
    private readonly store: ConfigStore,
    private readonly auth: AuthManager,
    private readonly localStore: LocalMusicStore,
    private readonly log: (message: string) => void
  ) {}

  async resolve(recordingId: string): Promise<PlaybackResolveOutcome> {
    if (typeof recordingId !== 'string' || !UUID_PATTERN.test(recordingId)) {
      return emptyOutcome({ errorCode: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' });
    }

    const files = this.localStore.listFiles(recordingId);
    if (files.length > 0) {
      const existing = files.find((file) => this.isReadableFile(file));
      if (!existing) {
        const first = files[0];
        return emptyOutcome({
          title: first.title,
          artists: first.artists,
          fileName: first.fileName,
          format: first.format,
          errorCode: 'LOCAL_FILE_MISSING',
          message: `找不到本地文件「${first.fileName}」，可能已被移动或删除；可在歌曲详情中重新关联本地文件。`
        });
      }
      this.log(`播放器解析本地音频 recordingId=${recordingId} format=${existing.format}`);
      return emptyOutcome({
        ok: true,
        kind: 'LOCAL',
        url: buildProtocolUrl(LOCAL_PLAYBACK_HOST, recordingId),
        title: existing.title,
        artists: existing.artists,
        durationMs: existing.durationMs,
        fileName: existing.fileName,
        format: existing.format
      });
    }

    const online = await this.describeOnline(recordingId);
    return online.outcome;
  }

  /** 停止播放：中止进行中的在线流并释放对应描述符；不传 recordingId 时释放全部 */
  stop(recordingId: string | null): { ok: boolean } {
    if (recordingId) {
      if (this.active?.recordingId === recordingId) {
        this.abortActiveStream('停止播放');
      }
      this.descriptors.delete(recordingId);
    } else {
      this.abortActiveStream('停止全部播放');
      this.descriptors.clear();
    }
    return { ok: true };
  }

  dispose(): void {
    this.abortActiveStream('应用退出');
    this.descriptors.clear();
    this.log('播放器资源已释放');
  }

  /** 本地文件协议：按 Range 直读本地文件，路径不会暴露给渲染进程 */
  async handleLocalProtocolRequest(request: Request): Promise<Response> {
    const recordingId = parseProtocolRecordingId(request.url, LOCAL_PLAYBACK_HOST);
    if (!recordingId) {
      return new Response('not found', { status: 404 });
    }
    const files = this.localStore.listFiles(recordingId);
    const file = files.find((item) => this.isReadableFile(item));
    if (!file) {
      this.log(`本地播放请求失败：文件不存在 recordingId=${recordingId}`);
      return new Response('local file missing', {
        status: 404,
        headers: { 'Cache-Control': 'no-store', 'X-Playback-Error': 'LOCAL_FILE_MISSING' }
      });
    }
    let size: number;
    try {
      size = statSync(file.filePath).size;
    } catch {
      return new Response('local file missing', {
        status: 404,
        headers: { 'Cache-Control': 'no-store', 'X-Playback-Error': 'LOCAL_FILE_MISSING' }
      });
    }
    const contentType = LOCAL_CONTENT_TYPES[file.format.toLowerCase()] ?? 'application/octet-stream';
    const parsedRange = normalizeRange(request.headers.get('range'), size);
    if (parsedRange === 'invalid') {
      return new Response(null, {
        status: 416,
        headers: {
          'Content-Range': `bytes */${size}`,
          'Accept-Ranges': 'bytes',
          'Cache-Control': 'no-store'
        }
      });
    }
    const start = parsedRange ? parsedRange.start : 0;
    const end = parsedRange ? parsedRange.end : size - 1;
    const headers: Record<string, string> = {
      'Content-Type': contentType,
      'Content-Length': String(size === 0 ? 0 : end - start + 1),
      'Accept-Ranges': 'bytes',
      'Cache-Control': 'no-store'
    };
    if (parsedRange) {
      headers['Content-Range'] = `bytes ${start}-${end}/${size}`;
    }
    const status = parsedRange ? 206 : 200;
    if (size === 0) {
      return new Response(new Uint8Array(0), { status, headers });
    }
    const stream = createReadStream(file.filePath, { start, end });
    return new Response(Readable.toWeb(stream) as unknown as BodyInit, { status, headers });
  }

  /** 在线试听协议：注入 Bearer 与 Range，只透传白名单响应头，不缓存字节 */
  async handleOnlineProtocolRequest(request: Request): Promise<Response> {
    const recordingId = parseProtocolRecordingId(request.url, ONLINE_PLAYBACK_HOST);
    if (!recordingId) {
      return new Response('not found', { status: 404 });
    }
    const entry = this.descriptors.get(recordingId);
    if (!entry || entry.expiresAtMs <= Date.now()) {
      return new Response('playback descriptor missing', {
        status: 410,
        headers: { 'Cache-Control': 'no-store', 'X-Playback-Error': 'DESCRIPTOR_MISSING' }
      });
    }

    this.abortActiveStream('切换播放');
    const controller = new AbortController();
    this.active = { recordingId, controller };
    const range = request.headers.get('range');
    try {
      let upstream = await this.openOnlineUpstream(entry, range, controller.signal);
      if (upstream.status === 410) {
        this.log(`在线试听返回 410，尝试重新获取描述符 recordingId=${recordingId}`);
        const refreshed = await this.describeOnline(recordingId);
        const next = this.descriptors.get(recordingId);
        if (refreshed.outcome.ok && next) {
          upstream = await this.openOnlineUpstream(next, range, controller.signal);
        }
      }
      const headers = new Headers();
      for (const name of STREAM_PASSTHROUGH_HEADERS) {
        const value = upstream.headers.get(name);
        if (value !== null) {
          headers.set(name, value);
        }
      }
      headers.set('Cache-Control', 'no-store');
      this.log(
        `在线试听流转发 recordingId=${recordingId} status=${upstream.status} range=${range ?? 'none'}`
      );
      return new Response(upstream.body, { status: upstream.status, headers });
    } catch (error) {
      const aborted = error instanceof Error && error.name === 'AbortError';
      this.log(
        `在线试听流中断 recordingId=${recordingId} aborted=${aborted} ${error instanceof Error ? error.message : String(error)}`
      );
      return new Response('在线试听暂不可用', {
        status: aborted ? 499 : 502,
        headers: {
          'Cache-Control': 'no-store',
          'X-Playback-Error': aborted ? 'ABORTED' : 'STREAM_FAILED'
        }
      });
    } finally {
      if (this.active?.controller === controller) {
        this.active = null;
      }
    }
  }

  private isReadableFile(file: LocalFileRecord): boolean {
    try {
      return existsSync(file.filePath) && statSync(file.filePath).isFile();
    } catch {
      return false;
    }
  }

  private abortActiveStream(reason: string): void {
    if (!this.active) {
      return;
    }
    const { controller, recordingId } = this.active;
    this.active = null;
    try {
      controller.abort();
      this.log(`在线试听流已中止 recordingId=${recordingId} reason=${reason}`);
    } catch (error) {
      this.log(`中止在线试听流失败：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  private async openOnlineUpstream(
    entry: OnlineDescriptor,
    range: string | null,
    signal: AbortSignal
  ): Promise<Response> {
    const token = this.auth.getAccessToken();
    if (!token) {
      throw new Error('未登录');
    }
    const config = this.store.get();
    const headers: Record<string, string> = { Authorization: `Bearer ${token}` };
    if (range) {
      headers.Range = range;
    }
    return fetch(`${config.apiBaseUrl}${entry.streamPath}`, { method: 'GET', headers, signal });
  }

  private async describeOnline(recordingId: string): Promise<{ outcome: PlaybackResolveOutcome }> {
    const sent = await this.send('GET', `/api/v1/library/recordings/${recordingId}/preview`);
    if (sent.kind === 'network') {
      this.log(`曲库试听描述网络失败 recordingId=${recordingId} ${sent.message}`);
      return {
        outcome: emptyOutcome({
          errorCode: 'CONNECTION_FAILED',
          message: '试听服务暂时连不上，请稍后重试。',
          retryable: true
        })
      };
    }
    if (sent.statusCode === 401) {
      return {
        outcome: emptyOutcome({ errorCode: 'UNAUTHENTICATED', message: '登录已失效，请重新登录。' })
      };
    }
    if (sent.statusCode === 404) {
      return {
        outcome: emptyOutcome({ errorCode: 'NOT_FOUND', message: '曲目不存在或不属于当前曲库。' })
      };
    }
    if (sent.statusCode === 400) {
      return {
        outcome: emptyOutcome({ errorCode: 'VALIDATION_FAILED', message: 'recordingId 格式非法。' })
      };
    }
    if (sent.statusCode !== 200) {
      this.log(`曲库试听描述失败 HTTP ${sent.statusCode} recordingId=${recordingId}`);
      return {
        outcome: emptyOutcome({
          errorCode: `HTTP_${sent.statusCode}`,
          message: '获取试听信息失败，请稍后重试。',
          retryable: sent.statusCode >= 500
        })
      };
    }
    const body = asRecord(parseJson(sent.text));
    if (!body || typeof body.available !== 'boolean') {
      return {
        outcome: emptyOutcome({ errorCode: 'INVALID_RESPONSE', message: '试听响应格式无法识别。' })
      };
    }
    if (!body.available) {
      const reason = typeof body.reason === 'string' ? body.reason : null;
      const mapped = previewReasonMessage(reason);
      const errorCode = reason === 'LOCAL_FILE_ONLY' ? 'LOCAL_FILE_MISSING' : (reason ?? 'NO_PREVIEW');
      this.log(`曲库试听不可用 recordingId=${recordingId} reason=${reason ?? 'none'}`);
      return {
        outcome: emptyOutcome({
          errorCode,
          message: mapped.message,
          retryable: mapped.retryable
        })
      };
    }
    const streamPath = sanitizeStreamPath(body.streamUrl);
    if (!streamPath) {
      return {
        outcome: emptyOutcome({ errorCode: 'INVALID_RESPONSE', message: '试听响应缺少合法的流地址。' })
      };
    }
    const expiresAt = typeof body.expiresAt === 'string' ? Date.parse(body.expiresAt) : Number.NaN;
    const expiresAtMs = Number.isFinite(expiresAt) ? expiresAt : Date.now() + DEFAULT_DESCRIPTOR_TTL_MS;
    this.descriptors.set(recordingId, { streamPath, expiresAtMs });
    this.log(
      `曲库在线试听可用 recordingId=${recordingId} source=${typeof body.source === 'string' ? body.source : 'unknown'}`
    );
    return {
      outcome: emptyOutcome({
        ok: true,
        kind: 'ONLINE',
        url: buildProtocolUrl(ONLINE_PLAYBACK_HOST, recordingId),
        source: typeof body.source === 'string' ? body.source : null,
        region: typeof body.region === 'string' ? body.region : null,
        durationSeconds: typeof body.durationSeconds === 'number' ? body.durationSeconds : null,
        license: typeof body.license === 'string' ? body.license : null,
        downloadAllowed: body.downloadAllowed === true
      })
    };
  }

  private async send(method: string, path: string): Promise<SendResult> {
    const token = this.auth.getAccessToken();
    const config = this.store.get();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), config.requestTimeoutMs);
    try {
      const response = await fetch(`${config.apiBaseUrl}${path}`, {
        method,
        signal: controller.signal,
        headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' }
      });
      const text = await response.text();
      if (response.status === 401) {
        this.auth.invalidateSession('登录已失效，请重新登录');
      }
      return { kind: 'response', statusCode: response.status, text };
    } catch (error) {
      const message =
        error instanceof Error && (error.name === 'AbortError' || error.name === 'TimeoutError')
          ? '请求超时'
          : error instanceof Error
            ? error.message
            : String(error);
      return { kind: 'network', message };
    } finally {
      clearTimeout(timer);
    }
  }
}
