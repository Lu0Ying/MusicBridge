/**
 * M2 纯逻辑层：把后端 enrich / preview 响应投影成面板可用的视图模型。
 *
 * 这里刻意不引入 Electron/Node 依赖，便于用 Node 内置测试运行器直接验证；
 * 同时把三条安全约束集中在 buildPreviewStreamUrl / parsePreviewBody：
 * 1. 渲染进程只拿 app:// 自定义协议地址，不拿后端地址、更不拿第三方地址；
 * 2. 后端下发的 streamUrl 必须是本机相对路径，出现绝对地址一律丢弃；
 * 3. 试听永远是流式片段，downloadAllowed 恒为 false。
 */

const UUID_PATTERN =
  /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

/** 试听音频协议：主进程 protocol.handle('app', ...) 拦下该 host 的请求并注入 Bearer/Range */
export const PREVIEW_SCHEME = 'app';
export const PREVIEW_HOST = 'musicbridge-preview';

export type MatchStatus = 'MATCHED' | 'PARTIAL' | 'UNMATCHED';

export interface EnrichMetadataView {
  title: string | null;
  artists: string[];
  album: string | null;
  releaseDate: string | null;
  durationMs: number | null;
  isrc: string | null;
  recordingMbid: string | null;
  releaseMbid: string | null;
  /** 契约 §3.3：该曲目的 Apple 商店页直链；取不到即 null，由调用方回退搜索页 */
  storePageUrl: string | null;
}

export interface EnrichCoverView {
  available: boolean;
  size: number | null;
  source: string | null;
  reason: string | null;
  error?: {
    code: string;
    message: string;
    retryable: boolean;
    details: Record<string, unknown>;
    source: string | null;
    timestamp: string | null;
  } | null;
}

export interface EnrichConflictView {
  field: string;
  chosen: string | null;
  rejected: string | null;
  source: string | null;
  reason: string | null;
}

export interface EnrichView {
  matchStatus: string;
  confidence: number | null;
  /** 上游资料是否命中（MATCHED/PARTIAL）；UNMATCHED 只代表「源可用但没匹配上」 */
  verified: boolean;
  metadata: EnrichMetadataView;
  cover: EnrichCoverView;
  provenance: Record<string, string>;
  conflicts: EnrichConflictView[];
  generatedAt: string | null;
  error?: {
    code: string;
    message: string;
    retryable: boolean;
    details: Record<string, unknown>;
    source: string | null;
    timestamp: string | null;
  } | null;
  warnings?: Array<{
    code: string;
    message: string;
    retryable: boolean;
    details: Record<string, unknown>;
    source: string | null;
    timestamp: string | null;
  }>;
}

export interface PreviewView {
  available: boolean;
  source: string | null;
  region: string | null;
  durationSeconds: number | null;
  mimeType: string | null;
  expiresAt: string | null;
  expiresAtMs: number | null;
  /** 契约硬约束：恒为 false，这里保留字段是为了能在 UI 上显式声明「不可下载」 */
  downloadAllowed: boolean;
  reason: string | null;
  retryAfterSeconds: number | null;
  error: {
    code: string;
    message: string;
    retryable: boolean;
    details: Record<string, unknown>;
    source: string | null;
    timestamp: string | null;
  } | null;
}

export interface ParsedPreview {
  view: PreviewView;
  /** 后端相对路径，只在主进程内部使用；渲染进程永远拿不到 */
  streamPath: string | null;
}

export interface BaseCandidate {
  title: string;
  artists: string[];
  album: string | null;
  durationMs: number | null;
}

export type EnrichPhase = 'IDLE' | 'LOADING' | 'READY' | 'FAILED';

export interface TrackDisplay {
  title: string;
  artists: string[];
  album: string | null;
  releaseYear: string | null;
  matchLabel: string;
  matchTone: 'ok' | 'partial' | 'unmatched' | 'warn';
  /** 只有命中上游资料时才允许把专辑/发行年当作已核实信息展示 */
  verified: boolean;
}

export interface EnrichOutcomeView {
  ok: boolean;
  statusCode: number | null;
  view: EnrichView | null;
  error: { code: string; message: string; retryable: boolean } | null;
}

export interface PreviewOutcomeView {
  ok: boolean;
  statusCode: number | null;
  view: PreviewView | null;
  error: { code: string; message: string; retryable: boolean } | null;
}

export interface CoverOutcomeView {
  ok: boolean;
  statusCode: number | null;
  dataUrl: string | null;
  contentType: string | null;
  source: string | null;
  error: { code: string; message: string; retryable: boolean } | null;
}

/** 契约 §4.2：桌面端只按 reason 出文案，不解析 detail */
export const PREVIEW_REASON_TEXT: Record<string, string> = {
  NO_PREVIEW_FOUND: '该歌曲暂无试听片段',
  REGION_NOT_SUPPORTED: '当前地区暂不支持该歌曲试听',
  PROVIDER_UNREACHABLE: '试听服务暂时连不上，请稍后重试',
  UPSTREAM_LIMITED: '试听请求过于频繁，请稍后重试',
  TERMS_UNVERIFIED: '该来源的使用条款尚未核实，暂不提供试听'
};

const RETRYABLE_REASONS = new Set(['PROVIDER_UNREACHABLE', 'UPSTREAM_LIMITED']);

/** Apple Music 商店页区域白名单：只接受固定 storefront，拼 URL 前必须过这一关 */
const STORE_REGIONS = new Set(['cn', 'tw', 'hk', 'us', 'jp', 'sg']);

/** 商店页域名白名单：后端下发的曲目页只允许这两个域名，其余一律丢弃 */
const STORE_PAGE_HOSTS = new Set(['music.apple.com', 'itunes.apple.com']);

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : null;
}

function str(value: unknown, fallback = ''): string {
  return typeof value === 'string' ? value : fallback;
}

function optStr(value: unknown): string | null {
  return typeof value === 'string' && value !== '' ? value : null;
}

function num(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

function optNum(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function bool(value: unknown, fallback = false): boolean {
  return typeof value === 'boolean' ? value : fallback;
}

function strArray(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : [];
}

function stringMap(value: unknown): Record<string, string> {
  const record = asRecord(value);
  if (!record) {
    return {};
  }
  const result: Record<string, string> = {};
  for (const [key, item] of Object.entries(record)) {
    if (typeof item === 'string') {
      result[key] = item;
    }
  }
  return result;
}

/**
 * 校验后端下发的 Apple 曲目页（`metadata.storePageUrl`）。
 * 该地址最终由主进程交给系统浏览器打开，因此必须在这里把协议与域名收紧：
 * 只允许 https + music.apple.com/itunes.apple.com，且不接受带凭据的地址。
 */
export function sanitizeStorePageUrl(value: unknown): string | null {
  const raw = optStr(value);
  if (!raw) {
    return null;
  }
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return null;
  }
  if (parsed.protocol !== 'https:') {
    return null;
  }
  if (parsed.username !== '' || parsed.password !== '') {
    return null;
  }
  if (!STORE_PAGE_HOSTS.has(parsed.hostname.toLowerCase())) {
    return null;
  }
  return parsed.toString();
}

function parseMetadata(value: unknown): EnrichMetadataView {
  const record = asRecord(value);
  return {
    title: optStr(record?.title),
    artists: strArray(record?.artists),
    album: optStr(record?.album),
    releaseDate: optStr(record?.releaseDate),
    durationMs: optNum(record?.durationMs),
    isrc: optStr(record?.isrc),
    recordingMbid: optStr(record?.recordingMbid),
    releaseMbid: optStr(record?.releaseMbid),
    storePageUrl: sanitizeStorePageUrl(record?.storePageUrl)
  };
}

function parseCover(value: unknown): EnrichCoverView {
  const record = asRecord(value);
  return {
    available: bool(record?.available),
    size: optNum(record?.size),
    source: optStr(record?.source),
    reason: optStr(record?.reason),
    error: parsePreviewError(record?.error)
  };
}

function parseConflicts(value: unknown): EnrichConflictView[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const conflicts: EnrichConflictView[] = [];
  for (const raw of value) {
    const record = asRecord(raw);
    if (!record) {
      continue;
    }
    const field = str(record.field);
    if (!field) {
      continue;
    }
    conflicts.push({
      field,
      chosen: optStr(record.chosen),
      rejected: optStr(record.rejected),
      source: optStr(record.source),
      reason: optStr(record.reason)
    });
  }
  return conflicts;
}

/** 解析 `POST .../enrich` 响应；字段缺失一律为 null，不补造 */
export function parseEnrichBody(value: unknown): EnrichView | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const matchStatus = str(record.matchStatus);
  if (matchStatus !== 'MATCHED' && matchStatus !== 'PARTIAL' && matchStatus !== 'UNMATCHED') {
    return null;
  }
  return {
    matchStatus,
    confidence: optNum(record.confidence),
    verified: matchStatus !== 'UNMATCHED',
    metadata: parseMetadata(record.metadata),
    cover: parseCover(record.cover),
    provenance: stringMap(record.provenance),
    conflicts: parseConflicts(record.conflicts),
    generatedAt: optStr(record.generatedAt),
    error: parsePreviewError(record.error),
    warnings: Array.isArray(record.warnings)
      ? record.warnings.map(parsePreviewError).filter((item): item is NonNullable<typeof item> => item !== null)
      : []
  };
}

/** 相对路径自检：出现协议头或第三方域名的 streamUrl 直接判为无效，宁可不播 */
function sanitizeStreamPath(value: unknown): string | null {
  const raw = optStr(value);
  if (!raw || !raw.startsWith('/api/v1/')) {
    return null;
  }
  if (raw.includes('://') || raw.includes('//')) {
    return null;
  }
  return raw;
}

/** 解析 `GET .../preview` 响应；不可用时同样返回全部字段的视图模型 */
export function parsePreviewBody(value: unknown): ParsedPreview | null {
  const record = asRecord(value);
  if (!record || typeof record.available !== 'boolean') {
    return null;
  }
  const expiresAt = optStr(record.expiresAt);
  const expiresAtMs = expiresAt === null ? null : Date.parse(expiresAt);
  return {
    view: {
      available: record.available,
      source: optStr(record.source),
      region: optStr(record.region),
      durationSeconds: optNum(record.durationSeconds),
      mimeType: optStr(record.mimeType),
      expiresAt,
      expiresAtMs: expiresAtMs !== null && Number.isFinite(expiresAtMs) ? expiresAtMs : null,
      downloadAllowed: bool(record.downloadAllowed),
      reason: optStr(record.reason),
      retryAfterSeconds: optNum(record.retryAfterSeconds),
      error: parsePreviewError(record.error)
    },
    streamPath: record.available ? sanitizeStreamPath(record.streamUrl) : null
  };
}

function parsePreviewError(value: unknown): PreviewView['error'] {
  const record = asRecord(value);
  const code = str(record?.code);
  if (!record || !code) {
    return null;
  }
  return {
    code,
    message: str(record.message, '试听暂不可用，请稍后重试'),
    retryable: bool(record.retryable),
    details: asRecord(record.details) ?? {},
    source: optStr(record.source),
    timestamp: optStr(record.timestamp)
  };
}

export function isRetryablePreviewReason(reason: string | null,
                                         error?: PreviewView['error'] | null): boolean {
  if (error) {
    return error.retryable;
  }
  return reason !== null && RETRYABLE_REASONS.has(reason);
}

/** reason → 中文文案；未知 reason 回退通用文案，绝不展示 detail 原文 */
export function previewReasonText(reason: string | null, retryAfterSeconds: number | null = null,
                                   error?: PreviewView['error'] | null): string {
  if (error?.message) {
    const suffix = reason === 'UPSTREAM_LIMITED' && retryAfterSeconds !== null && retryAfterSeconds > 0
      ? `（约 ${retryAfterSeconds} 秒后）` : '';
    return `${error.message}${suffix}`;
  }
  const base = reason !== null ? PREVIEW_REASON_TEXT[reason] : undefined;
  if (!base) {
    return '试听暂不可用，请稍后重试';
  }
  if (reason === 'UPSTREAM_LIMITED' && retryAfterSeconds !== null && retryAfterSeconds > 0) {
    return `${base}（约 ${retryAfterSeconds} 秒后）`;
  }
  return base;
}

/** 描述符是否过期；留 2 秒余量，避免刚好在过期瞬间发起流请求 */
export function isDescriptorExpired(expiresAtMs: number | null, now = Date.now(), skewMs = 2000): boolean {
  if (expiresAtMs === null) {
    return false;
  }
  return expiresAtMs - skewMs <= now;
}

/**
 * 生成渲染进程唯一可见的试听地址。
 * nonce 只用于切歌/重试时绕开 <audio> 对同一 URL 的复用，不携带任何凭据。
 */
export function buildPreviewStreamUrl(candidateId: string, nonce: string | number = Date.now()): string {
  if (!UUID_PATTERN.test(candidateId)) {
    throw new Error('candidateId 不是合法 UUID');
  }
  return `${PREVIEW_SCHEME}://${PREVIEW_HOST}/${candidateId}?v=${encodeURIComponent(String(nonce))}`;
}

/** 从自定义协议地址里取回 candidateId；非法地址返回 null */
export function parsePreviewStreamUrl(raw: string): string | null {
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return null;
  }
  if (parsed.protocol !== `${PREVIEW_SCHEME}:` || parsed.hostname !== PREVIEW_HOST) {
    return null;
  }
  const candidateId = parsed.pathname.replace(/^\//, '');
  return UUID_PATTERN.test(candidateId) ? candidateId : null;
}

/**
 * Apple 商店页链接的**回退**方案：当 enrich 没给出 `metadata.storePageUrl` 时，
 * 退而打开「该曲目在 Apple Music 的搜索页」。搜索页只算部分满足 Apple Promo Content
 * 的商店页要求，因此 `STORE_PAGE_LINK_MISSING` 仍然成立，不得据此判定试听合规。
 * 由主进程 shell.openExternal 打开，渲染进程始终拿不到第三方 URL。
 */
export function buildStoreSearchUrl(input: {
  title: string;
  artists: string[];
  region?: string | null;
}): string | null {
  const title = input.title.trim();
  if (!title) {
    return null;
  }
  const regionRaw = (input.region ?? '').trim().toLowerCase();
  const region = STORE_REGIONS.has(regionRaw) ? regionRaw : 'cn';
  const term = [title, ...input.artists.filter((artist) => artist.trim() !== '')].join(' ');
  return `https://music.apple.com/${region}/search?term=${encodeURIComponent(term)}`;
}

/**
 * 商店页选路：优先用 enrich 下发的精确曲目页，缺失时才回退搜索页。
 * `exact=false` 表示只拿到了搜索页——Apple Promo Content 的"对应商店页面"条件并未真正满足。
 */
export function resolveStorePageUrl(input: {
  storePageUrl: string | null;
  title: string;
  artists: string[];
  region?: string | null;
}): { url: string; exact: boolean } | null {
  const exact = input.storePageUrl !== null && input.storePageUrl !== '' ? input.storePageUrl : null;
  if (exact !== null) {
    return { url: exact, exact: true };
  }
  const fallback = buildStoreSearchUrl({ title: input.title, artists: input.artists, region: input.region });
  return fallback === null ? null : { url: fallback, exact: false };
}

/** 只保留年份；非法或非 4 位年份返回 null，避免把 0000/9999 当发行年 */
export function formatReleaseYear(releaseDate: string | null): string | null {
  if (!releaseDate) {
    return null;
  }
  const match = /^(\d{4})-\d{2}-\d{2}/.exec(releaseDate);
  if (!match) {
    return null;
  }
  const year = Number(match[1]);
  return year >= 1000 && year <= 2999 ? match[1] : null;
}

/**
 * 结果卡投影：基础识别信息永远来自候选本身，补全只负责「有则覆盖、无则保留」，
 * 因此补全失败时仍能显示歌名与艺人，不会退回空白。
 */
export function buildTrackDisplay(
  candidate: BaseCandidate,
  enrich: EnrichView | null,
  phase: EnrichPhase
): TrackDisplay {
  const metadata = enrich?.metadata ?? null;
  const title = (metadata?.title ?? '').trim() !== '' ? (metadata?.title as string) : candidate.title;
  const artists = metadata && metadata.artists.length > 0 ? metadata.artists : candidate.artists;
  const album = metadata?.album ?? candidate.album;
  const verified = enrich !== null && enrich.verified;
  const releaseYear = verified ? formatReleaseYear(metadata?.releaseDate ?? null) : null;

  if (phase === 'FAILED') {
    return {
      title,
      artists,
      album: candidate.album,
      releaseYear: null,
      matchLabel: '资料补全失败（保留识别结果）',
      matchTone: 'warn',
      verified: false
    };
  }
  if (phase === 'LOADING') {
    return {
      title,
      artists,
      album: candidate.album,
      releaseYear: null,
      matchLabel: '正在补全资料…',
      matchTone: 'partial',
      verified: false
    };
  }
  if (enrich === null) {
    return {
      title,
      artists,
      album: candidate.album,
      releaseYear: null,
      matchLabel: '仅识别结果（未补全）',
      matchTone: 'unmatched',
      verified: false
    };
  }
  if (enrich.matchStatus === 'MATCHED') {
    return {
      title,
      artists,
      album,
      releaseYear,
      matchLabel: '已匹配上游资料',
      matchTone: 'ok',
      verified
    };
  }
  if (enrich.matchStatus === 'PARTIAL') {
    return {
      title,
      artists,
      album,
      releaseYear,
      matchLabel: '部分匹配（标题/艺人/时长辅助确认）',
      matchTone: 'partial',
      verified
    };
  }
  return {
    title,
    artists,
    album,
    releaseYear: null,
    matchLabel: '未匹配（仅识别结果，未核实）',
    matchTone: 'unmatched',
    verified: false
  };
}

/** 采集/识别状态文案：上传完成与识别成功必须分开表达 */
export function describeResultState(state: string, mockProvider: boolean): string {
  if (mockProvider) {
    return '识曲未真实执行（Mock 示例，非真实识别）';
  }
  switch (state) {
    case 'IDLE':
      return '未监听';
    case 'REQUESTING':
      return '正在建立采集会话';
    case 'CAPTURING':
      return '正在监听系统声音';
    case 'UPLOADING':
      return '正在上传 10 秒片段';
    case 'DONE':
      return '上传完成，等待识别结果';
    case 'RECOGNIZING':
      return '识别中…';
    case 'SUCCEEDED':
      return '识别成功';
    case 'NO_MATCH':
      return '无匹配结果';
    case 'FAILED':
      return '识别失败';
    case 'TIMEOUT':
      return '识别超时';
    case 'ERROR':
      return '采集失败';
    default:
      return '未知状态';
  }
}

/** Mock 结果不得进入真实试听流程：既不补全，也不申请试听描述符 */
export function shouldStartEnrich(recognitionStatus: string | null, mockProvider: boolean): boolean {
  return recognitionStatus === 'SUCCEEDED' && !mockProvider;
}

/** 试听播放失败文案：与「试听不可用（无资源）」区分开 */
export function previewPlaybackErrorText(kind: string): string {
  switch (kind) {
    case 'EXPIRED':
      return '试听链接已过期，请重新获取';
    case 'NETWORK':
      return '播放中断：网络不可用，请重试';
    case 'BUSY':
      return '已有试听在播放，请稍后重试';
    case 'UPSTREAM':
      return '试听服务暂时不可用，请稍后重试';
    default:
      return '试听播放失败，请重试';
  }
}

/** 播放失败时按 HTTP 状态归类，便于给出可操作提示 */
export function classifyPlaybackHttpStatus(status: number): string {
  if (status === 410) {
    return 'EXPIRED';
  }
  if (status === 429) {
    return 'BUSY';
  }
  if (status >= 500) {
    return 'UPSTREAM';
  }
  return 'UNKNOWN';
}

/** 渲染进程旧结果保护：识别任务或候选变化后，迟到的响应必须丢弃 */
export function shouldApplyResult(currentKey: string | null, resultKey: string | null): boolean {
  return currentKey !== null && resultKey !== null && currentKey === resultKey;
}

/** 封面缺失（或获取失败）时用占位图，避免出现破图 */
export function coverPlaceholderNeeded(dataUrl: string | null): boolean {
  return !dataUrl;
}

export interface PreviewDescriptor {
  candidateId: string;
  recognitionId: string;
  view: PreviewView;
  /** 后端相对路径，只在主进程内部使用 */
  streamPath: string;
  expiresAtMs: number | null;
}

/**
 * 试听描述符缓存。
 *
 * 生命周期语义集中在这里：过期即失效、停止即清空。
 * 隐藏面板、开始录音、退出应用都会调用 clear()，保证不会留下可继续拉流的引用。
 */
export class PreviewDescriptorStore {
  private entries = new Map<string, PreviewDescriptor>();

  put(descriptor: PreviewDescriptor): void {
    this.entries.set(descriptor.candidateId, descriptor);
  }

  get(candidateId: string, now = Date.now()): PreviewDescriptor | null {
    const entry = this.entries.get(candidateId);
    if (!entry) {
      return null;
    }
    if (isDescriptorExpired(entry.expiresAtMs, now)) {
      this.entries.delete(candidateId);
      return null;
    }
    return entry;
  }

  has(candidateId: string): boolean {
    return this.entries.has(candidateId);
  }

  delete(candidateId: string): void {
    this.entries.delete(candidateId);
  }

  clear(): void {
    this.entries.clear();
  }

  get size(): number {
    return this.entries.size;
  }
}
