import { shell } from 'electron';
import { ConfigStore } from './config';
import type { AuthManager } from './auth';
import {
  buildPreviewStreamUrl,
  classifyPlaybackHttpStatus,
  parseEnrichBody,
  parsePreviewBody,
  parsePreviewStreamUrl,
  previewPlaybackErrorText,
  PreviewDescriptorStore,
  resolveStorePageUrl,
  type CoverOutcomeView,
  type EnrichOutcomeView,
  type EnrichView,
  type PreviewDescriptor,
  type PreviewOutcomeView,
  type PreviewView
} from './preview-descriptor';

const UUID_PATTERN =
  /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
const RECOGNITION_PATH = '/api/v1/recognitions';
const COVER_SIZE_WHITELIST = new Set([250, 500]);
const COVER_TYPE_WHITELIST = new Set(['image/jpeg', 'image/png']);
/** 允许透传给渲染进程的流式响应头：其余（含 set-cookie、location）一律丢弃 */
const STREAM_PASSTHROUGH_HEADERS = [
  'content-type',
  'content-length',
  'content-range',
  'accept-ranges',
  'cache-control'
];

interface ActiveStream {
  candidateId: string;
  controller: AbortController;
}

export interface StreamUrlOutcome {
  ok: boolean;
  url: string | null;
  error: { code: string; message: string; retryable: boolean } | null;
}

type SendResult =
  | { kind: 'no-token' }
  | { kind: 'network'; message: string }
  | { kind: 'response'; statusCode: number; text: string };

function candidatePath(recognitionId: string, candidateId: string): string {
  return `${RECOGNITION_PATH}/${recognitionId}/candidates/${candidateId}`;
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function fail(code: string, message: string, retryable = false): { code: string; message: string; retryable: boolean } {
  return { code, message, retryable };
}

/**
 * 送去渲染进程的补全结果副本：清掉 Apple 曲目页地址。
 * 渲染进程既不导航也不加载第三方地址，"打开商店页"统一由主进程从 enrichCache 取。
 */
function rendererSafeEnrich(view: EnrichView): EnrichView {
  return { ...view, metadata: { ...view.metadata, storePageUrl: null } };
}

/**
 * 试听与补全的主进程控制器。
 *
 * 安全边界：
 * 1. 令牌只在这里附加，渲染进程只能拿到 app:// 地址与投影后的视图模型；
 * 2. 描述符与音频只在内存/网络中流转，不写磁盘、不做响应缓存；
 * 3. 任何时刻最多保留一路试听流，新的播放会先中止旧流。
 */
export class PreviewController {
  private descriptors = new PreviewDescriptorStore();
  private enrichCache = new Map<string, EnrichView>();
  private active: ActiveStream | null = null;

  constructor(
    private readonly store: ConfigStore,
    private readonly auth: AuthManager,
    private readonly log: (message: string) => void
  ) {}

  async enrich(recognitionId: string, candidateId: string): Promise<EnrichOutcomeView> {
    if (!UUID_PATTERN.test(recognitionId) || !UUID_PATTERN.test(candidateId)) {
      return { ok: false, statusCode: null, view: null, error: fail('VALIDATION_FAILED', '任务或候选 ID 不是合法 UUID') };
    }
    const sent = await this.send('POST', `${candidatePath(recognitionId, candidateId)}/enrich`, {});
    if (sent.kind === 'no-token') {
      return { ok: false, statusCode: 401, view: null, error: fail('UNAUTHENTICATED', '请先登录', false) };
    }
    if (sent.kind === 'network') {
      this.log(`候选补全网络失败：${sent.message}`);
      return {
        ok: false,
        statusCode: null,
        view: null,
        error: fail('CONNECTION_FAILED', '连接后端失败，请稍后重试', true)
      };
    }
    if (sent.statusCode !== 200) {
      const error = this.mapHttpError(sent.statusCode, sent.text);
      this.log(`候选补全失败 HTTP ${sent.statusCode} code=${error.code}`);
      return { ok: false, statusCode: sent.statusCode, view: null, error };
    }
    const view = parseEnrichBody(parseJson(sent.text));
    if (!view) {
      return { ok: false, statusCode: sent.statusCode, view: null, error: fail('INVALID_RESPONSE', '补全响应格式无法识别') };
    }
    this.enrichCache.set(candidateId, view);
    this.log(
      `候选补全完成 candidateId=${candidateId} match=${view.matchStatus} cover=${view.cover.available ? view.cover.source ?? 'unknown' : 'none'} 曲目页=${view.metadata.storePageUrl !== null}`
    );
    return { ok: true, statusCode: sent.statusCode, view: rendererSafeEnrich(view), error: null };
  }

  async describe(recognitionId: string, candidateId: string, force = false): Promise<PreviewOutcomeView> {
    if (!UUID_PATTERN.test(recognitionId) || !UUID_PATTERN.test(candidateId)) {
      return { ok: false, statusCode: null, view: null, error: fail('VALIDATION_FAILED', '任务或候选 ID 不是合法 UUID') };
    }
    const cached = this.descriptors.get(candidateId);
    if (!force && cached && cached.recognitionId === recognitionId) {
      return { ok: true, statusCode: 200, view: cached.view, error: null };
    }
    const sent = await this.send('GET', `${candidatePath(recognitionId, candidateId)}/preview`);
    if (sent.kind === 'no-token') {
      return { ok: false, statusCode: 401, view: null, error: fail('UNAUTHENTICATED', '请先登录') };
    }
    if (sent.kind === 'network') {
      this.log(`试听描述符网络失败：${sent.message}`);
      return {
        ok: false,
        statusCode: null,
        view: null,
        error: fail('CONNECTION_FAILED', '试听服务暂时连不上，请稍后重试', true)
      };
    }
    if (sent.statusCode !== 200) {
      const error = this.mapHttpError(sent.statusCode, sent.text);
      this.log(`试听描述符失败 HTTP ${sent.statusCode} code=${error.code}`);
      return { ok: false, statusCode: sent.statusCode, view: null, error };
    }
    const parsed = parsePreviewBody(parseJson(sent.text));
    if (!parsed) {
      return { ok: false, statusCode: sent.statusCode, view: null, error: fail('INVALID_RESPONSE', '试听响应格式无法识别') };
    }
    if (parsed.view.available && parsed.streamPath) {
      this.descriptors.put({
        candidateId,
        recognitionId,
        view: parsed.view,
        streamPath: parsed.streamPath,
        expiresAtMs: parsed.view.expiresAtMs
      });
    } else {
      this.descriptors.delete(candidateId);
    }
    this.log(
      `试听描述符 candidateId=${candidateId} available=${parsed.view.available} source=${parsed.view.source ?? 'none'} reason=${parsed.view.reason ?? 'none'}`
    );
    return { ok: true, statusCode: sent.statusCode, view: parsed.view, error: null };
  }

  /** 只返回 app:// 地址；描述符缺失或过期时要求先重新 describe */
  streamUrl(candidateId: string): StreamUrlOutcome {
    if (!UUID_PATTERN.test(candidateId)) {
      return { ok: false, url: null, error: fail('VALIDATION_FAILED', '候选 ID 不是合法 UUID') };
    }
    const entry = this.descriptors.get(candidateId);
    if (!entry) {
      return { ok: false, url: null, error: fail('DESCRIPTOR_MISSING', '试听链接已失效，请重新获取', true) };
    }
    return { ok: true, url: buildPreviewStreamUrl(candidateId), error: null };
  }

  /**
   * app:// 协议处理：注入 Bearer 与 Range，只透传白名单响应头。
   * 附带一次过期自愈：上游返回 410 时重新 describe 并重试一次。
   */
  async handleProtocolRequest(request: Request): Promise<Response> {
    const candidateId = parsePreviewStreamUrl(request.url);
    if (!candidateId) {
      return new Response('not found', { status: 404 });
    }
    const entry = this.descriptors.get(candidateId);
    if (!entry) {
      return new Response('preview descriptor missing', { status: 410 });
    }

    // 单用户单路：新的播放请求先中止仍在传输的旧流，避免后端返回 PREVIEW_BUSY
    this.abortActiveStream('切换试听流');

    const controller = new AbortController();
    this.active = { candidateId, controller };
    const range = request.headers.get('range');
    try {
      let upstream = await this.openUpstream(entry, range, controller.signal);
      if (upstream.status === 410) {
        this.log(`试听流返回 410，尝试重新获取描述符 candidateId=${candidateId}`);
        const refreshed = await this.describe(entry.recognitionId, candidateId, true);
        const next = this.descriptors.get(candidateId);
        if (refreshed.ok && refreshed.view?.available && next) {
          upstream = await this.openUpstream(next, range, controller.signal);
        }
      }
      const headers = new Headers();
      for (const name of STREAM_PASSTHROUGH_HEADERS) {
        const value = upstream.headers.get(name);
        if (value !== null) {
          headers.set(name, value);
        }
      }
      // 试听一律不落盘、不进 HTTP 缓存
      headers.set('Cache-Control', 'no-store');
      this.log(`试听流转发 candidateId=${candidateId} status=${upstream.status} range=${range ?? 'none'}`);
      return new Response(upstream.body, { status: upstream.status, headers });
    } catch (error) {
      const aborted = error instanceof Error && error.name === 'AbortError';
      this.log(`试听流中断 candidateId=${candidateId} aborted=${aborted} ${error instanceof Error ? error.message : String(error)}`);
      const code = aborted ? 'ABORTED' : 'STREAM_FAILED';
      return new Response(previewPlaybackErrorText(classifyPlaybackHttpStatus(502)), {
        status: aborted ? 499 : 502,
        headers: { 'Cache-Control': 'no-store', 'X-Preview-Error': code }
      });
    } finally {
      if (this.active?.controller === controller) {
        this.active = null;
      }
    }
  }

  async loadCover(
    recognitionId: string,
    candidateId: string,
    size = 500
  ): Promise<CoverOutcomeView> {
    if (!UUID_PATTERN.test(recognitionId) || !UUID_PATTERN.test(candidateId)) {
      return { ok: false, statusCode: null, dataUrl: null, contentType: null, source: null, error: fail('VALIDATION_FAILED', '任务或候选 ID 不是合法 UUID') };
    }
    if (!COVER_SIZE_WHITELIST.has(size)) {
      return { ok: false, statusCode: null, dataUrl: null, contentType: null, source: null, error: fail('VALIDATION_FAILED', '封面尺寸只支持 250 或 500') };
    }
    const token = this.auth.getAccessToken();
    if (!token) {
      return { ok: false, statusCode: 401, dataUrl: null, contentType: null, source: null, error: fail('UNAUTHENTICATED', '请先登录') };
    }
    const config = this.store.get();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), config.requestTimeoutMs);
    try {
      const response = await fetch(
        `${config.apiBaseUrl}${candidatePath(recognitionId, candidateId)}/cover?size=${size}`,
        {
          method: 'GET',
          signal: controller.signal,
          headers: { Authorization: `Bearer ${token}` }
        }
      );
      if (response.status === 401) {
        this.auth.invalidateSession('登录已失效，请重新登录');
        return { ok: false, statusCode: 401, dataUrl: null, contentType: null, source: null, error: fail('UNAUTHENTICATED', '登录已失效，请重新登录') };
      }
      if (response.status !== 200) {
        const contentType = response.headers.get('content-type') ?? '';
        const text = contentType.includes('json') ? await response.text() : '';
        const error = this.mapHttpError(response.status, text);
        this.log(`封面获取失败 HTTP ${response.status} code=${error.code}`);
        return { ok: false, statusCode: response.status, dataUrl: null, contentType: null, source: null, error };
      }
      const contentType = (response.headers.get('content-type') ?? '').split(';')[0].trim().toLowerCase();
      if (!COVER_TYPE_WHITELIST.has(contentType)) {
        this.log(`封面响应类型不在白名单：${contentType || 'unknown'}`);
        return { ok: false, statusCode: response.status, dataUrl: null, contentType, source: null, error: fail('COVER_TYPE_REJECTED', '封面格式不受支持') };
      }
      const bytes = Buffer.from(await response.arrayBuffer());
      this.log(`封面已获取 candidateId=${candidateId} size=${size} type=${contentType} bytes=${bytes.length}`);
      return {
        ok: true,
        statusCode: response.status,
        dataUrl: `data:${contentType};base64,${bytes.toString('base64')}`,
        contentType,
        source: response.headers.get('x-cover-source'),
        error: null
      };
    } catch (error) {
      this.log(`封面请求异常：${error instanceof Error ? error.message : String(error)}`);
      return { ok: false, statusCode: null, dataUrl: null, contentType: null, source: null, error: fail('CONNECTION_FAILED', '封面暂时无法获取', true) };
    } finally {
      clearTimeout(timer);
    }
  }

  /**
   * 打开 Apple 商店页：优先用 enrich 下发的真实曲目页（`metadata.storePageUrl`），
   * 只有缺失时才回退到搜索页。URL 全部由主进程决定，渲染进程只传候选 ID。
   */
  async openStorePage(candidateId: string): Promise<{ ok: boolean; error: string | null }> {
    const enrich = this.enrichCache.get(candidateId);
    const entry = this.descriptors.get(candidateId);
    if (!enrich) {
      return { ok: false, error: '缺少曲目资料，无法打开商店页' };
    }
    const resolved = resolveStorePageUrl({
      storePageUrl: enrich.metadata.storePageUrl,
      title: enrich.metadata.title ?? '',
      artists: enrich.metadata.artists,
      region: entry?.view.region ?? null
    });
    if (!resolved) {
      return { ok: false, error: '缺少曲目名称，无法打开商店页' };
    }
    try {
      await shell.openExternal(resolved.url);
      this.log(
        `已在系统浏览器打开 Apple 商店页 candidateId=${candidateId} 精确曲目页=${resolved.exact}`
      );
      return { ok: true, error: null };
    } catch (error) {
      this.log(`打开商店页失败：${error instanceof Error ? error.message : String(error)}`);
      return { ok: false, error: '打开商店页失败' };
    }
  }

  /** 隐藏面板 / 开始录音 / 退出：停止并释放全部试听资源 */
  releaseAll(reason: string): void {
    const hadDescriptor = this.descriptors.size > 0;
    this.abortActiveStream(reason);
    this.descriptors.clear();
    // 补全结果只是公开曲目资料，不含试听链接与凭据；保留它，
    // 面板再次显示时 Apple 商店页入口才不会因为缺资料而失效。
    if (hadDescriptor) {
      this.log(`试听资源已释放（${reason}）`);
    }
  }

  releaseCandidate(candidateId: string, reason: string): void {
    if (this.active?.candidateId === candidateId) {
      this.abortActiveStream(reason);
    }
    this.descriptors.delete(candidateId);
    this.enrichCache.delete(candidateId);
  }

  dispose(): void {
    this.releaseAll('应用退出');
  }

  private abortActiveStream(reason: string): void {
    if (!this.active) {
      return;
    }
    const { controller, candidateId } = this.active;
    this.active = null;
    try {
      controller.abort();
      this.log(`试听流已中止 candidateId=${candidateId} reason=${reason}`);
    } catch (error) {
      this.log(`中止试听流失败：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  private async openUpstream(
    entry: PreviewDescriptor,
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

  private async send(method: string, path: string, payload?: unknown): Promise<SendResult> {
    const token = this.auth.getAccessToken();
    if (!token) {
      return { kind: 'no-token' };
    }
    const config = this.store.get();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), config.requestTimeoutMs);
    try {
      const headers: Record<string, string> = {
        Authorization: `Bearer ${token}`,
        Accept: 'application/json'
      };
      if (payload !== undefined) {
        headers['Content-Type'] = 'application/json';
      }
      const response = await fetch(`${config.apiBaseUrl}${path}`, {
        method,
        signal: controller.signal,
        headers,
        body: payload === undefined ? undefined : JSON.stringify(payload)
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

  /** 后端错误码 → 用户可见文案；不把上游 detail 或响应原文透出给渲染进程 */
  private mapHttpError(status: number, text: string): { code: string; message: string; retryable: boolean } {
    const body = parseJson(text);
    const record = typeof body === 'object' && body !== null ? (body as Record<string, unknown>) : null;
    const code = typeof record?.code === 'string' ? record.code : `HTTP_${status}`;
    switch (code) {
      case 'METADATA_UNAVAILABLE':
        return fail('METADATA_UNAVAILABLE', '资料补全暂不可用，请稍后重试', true);
      case 'TASK_NOT_SUCCEEDED':
        return fail('TASK_NOT_SUCCEEDED', '识别任务尚未成功，无法补全资料');
      case 'PREVIEW_NOT_AVAILABLE':
        return fail('PREVIEW_NOT_AVAILABLE', '该歌曲暂无可用试听');
      case 'PREVIEW_EXPIRED':
        return fail('PREVIEW_EXPIRED', '试听链接已过期，请重新获取', true);
      case 'PREVIEW_BUSY':
        return fail('PREVIEW_BUSY', '已有试听在播放，请稍后重试', true);
      case 'RATE_LIMITED':
        return fail('RATE_LIMITED', '请求过于频繁，请稍后重试', true);
      case 'COVER_NOT_FOUND':
        return fail('COVER_NOT_FOUND', '该歌曲没有封面');
      case 'COVER_UPSTREAM_FAILED':
        return fail('COVER_UPSTREAM_FAILED', '封面服务暂时不可用', true);
      case 'UNAUTHENTICATED':
        return fail('UNAUTHENTICATED', '登录已失效，请重新登录');
      default:
        break;
    }
    if (status === 404) {
      return fail(code, '资源不存在或不属于当前用户');
    }
    if (status === 503) {
      return fail(code, '资料补全暂不可用，请稍后重试', true);
    }
    if (status >= 500) {
      return fail(code, '后端暂时不可用，请稍后重试', true);
    }
    return fail(code, '请求失败');
  }
}
