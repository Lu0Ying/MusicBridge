import { ConfigStore } from './config';
import type { AuthManager } from './auth';
import type { DownloadTaskView } from './local-music-policy';

const UUID_PATTERN = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
const RECOGNITION_PATH = '/api/v1/recognitions';
const LIBRARY_PATH = '/api/v1/library/recordings';

export type RecognitionStatus = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'NO_MATCH' | 'FAILED' | 'CANCELLED';

export interface UserErrorView {
  code: string;
  message: string;
  retryable: boolean;
  details: Record<string, unknown>;
  source: string | null;
  timestamp: string | null;
}

export interface RecognitionError {
  kind: string;
  message: string;
  retryable?: boolean;
  details?: Record<string, unknown>;
  source?: string | null;
  timestamp?: string | null;
}

export interface RecognitionCandidate {
  candidateId: string;
  title: string;
  artists: string[];
  album: string | null;
  durationMs: number | null;
  candidateReleaseHint: string | null;
  confidence: number | null;
  externalIds: Record<string, string>;
  recordingId: string | null;
}

export interface RecognitionTaskError {
  code: string;
  message: string;
  retryable: boolean;
  details?: Record<string, unknown>;
  source?: string | null;
  timestamp?: string | null;
}

export interface RecognitionTask {
  recognitionId: string;
  status: RecognitionStatus;
  inputType: string;
  clipId: string | null;
  requestedAt: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  expiresAt: string | null;
  providerId: string | null;
  mock?: boolean;
  cacheHit: boolean;
  stale: boolean;
  externalCalls: number;
  switches: number;
  candidates: RecognitionCandidate[];
  error: RecognitionTaskError | null;
}

export interface RecognitionSubmitResult {
  recognitionId: string;
  status: string;
  inputType: string;
  deduplicated: boolean;
  requestedAt: string | null;
  expiresAt: string | null;
  pollAfterMs: number;
  pollUrl: string;
}

export interface RecognitionConfirmResult {
  recognitionId: string;
  candidateId: string;
  recordingId: string;
  addedToLibrary: boolean;
  confirmedAt: string | null;
}

export interface RecognitionSubmitOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  submit: RecognitionSubmitResult | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface RecognitionQueryOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  task: RecognitionTask | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface RecognitionConfirmOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  result: RecognitionConfirmResult | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface LibraryRecording {
  recordingId: string;
  title: string;
  artists: string[];
  durationMs: number | null;
  versionType: string;
  externalIds: Record<string, string>;
}

export interface LibraryWork {
  workId: string;
  title: string;
  language: string | null;
  localPlaceholder: boolean;
}

export interface LibraryReleaseTrack {
  releaseTrackId: string;
  discNumber: number;
  trackNumber: number;
  position: number;
  durationMs: number | null;
}

export interface LibraryRelease {
  releaseId: string;
  title: string;
  releaseDate: string | null;
  country: string | null;
  status: string | null;
  mediumFormat: string | null;
  isLocalPlaceholder: boolean;
}

export interface LibraryItem {
  addedAt: string | null;
  favorite: boolean;
  source: string | null;
  recording: LibraryRecording;
  work: LibraryWork;
  releaseTrack: LibraryReleaseTrack | null;
  release: LibraryRelease | null;
}

export interface LibraryPage {
  items: LibraryItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface LibraryOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  page: LibraryPage | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface LibraryDetailOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  item: LibraryItem | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface LocalRecordingImportInput {
  title: string;
  artists: string[];
  album: string | null;
  durationMs: number | null;
}

export interface LibraryImportOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  item: LibraryItem | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface RecordingSourceCapability {
  capability: string;
  available: boolean;
  reason: string | null;
  detail: string | null;
  url: string | null;
  error?: UserErrorView | null;
}

export interface RecordingDownloadSource {
  sourceId: string;
  providerId: string;
  providerName: string;
  capability: string;
  title: string;
  artists: string[];
  album: string | null;
  fileName: string;
  format: string;
  mimeType: string | null;
  sizeBytes: number | null;
  quality: string | null;
  license: string | null;
  licenseUrl: string | null;
  pageUrl: string | null;
}

export interface RecordingSourcesView {
  recordingId: string;
  downloadAvailable: boolean;
  downloadUnavailableReason: string | null;
  downloadUnavailableDetail: string | null;
  retryAfterSeconds: number | null;
  downloadSources: RecordingDownloadSource[];
  capabilities: RecordingSourceCapability[];
  error?: UserErrorView | null;
}

export interface RecordingSourcesOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  sources: RecordingSourcesView | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface DownloadTaskOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  task: DownloadTaskView | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface DownloadTaskListOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  items: DownloadTaskView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  error: RecognitionError | null;
  unauthorized: boolean;
}


export interface WebContextView {
  id: string;
  pageTitle: string;
  pageUrl: string;
  pageOrigin: string;
  videoTitle: string | null;
  playbackPositionMs: number | null;
  capturedAt: string | null;
  recordingId: string | null;
  recordingTitle: string | null;
  favorite: boolean;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface WebContextPage {
  items: WebContextView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface WebContextOutcome extends SimpleOutcome {
  context: WebContextView | null;
}

export interface WebContextListOutcome extends SimpleOutcome {
  page: WebContextPage | null;
}

export interface ExtensionPairingView {
  token: string;
  boundUserId: string;
  extensionEndpoint: { available: boolean; statusPath: string };
}

export interface ExtensionPairingOutcome extends SimpleOutcome {
  pairing: ExtensionPairingView | null;
}

export interface ServiceStatusView {
  backend: string;
  database: { status: string; detail: string };
  preview: { enabled: boolean; detail: string; complianceDetail: string | null };
  argosModel: {
    available: boolean;
    reason: string | null;
    detail: string | null;
    sampleSourceLanguage: string;
    sampleTargetLanguage: string;
  };
  extensionPairingConfigured: boolean;
  checkedAt: string | null;
}

export interface ServiceStatusOutcome extends SimpleOutcome {
  status: ServiceStatusView | null;
}

interface JsonRequestResult {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  body: Record<string, unknown> | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

type SendResult =
  | { kind: 'no-token' }
  | { kind: 'network'; error: RecognitionError; durationMs: number }
  | {
      kind: 'response';
      statusCode: number;
      text: string;
      retryAfterSeconds: number | null;
      durationMs: number;
    };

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

function str(value: unknown, fallback = ''): string {
  return typeof value === 'string' ? value : fallback;
}

function optStr(value: unknown): string | null {
  return typeof value === 'string' ? value : null;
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

function safeRecord(value: unknown): Record<string, unknown> {
  return asRecord(value) ?? {};
}

function parseUserError(value: unknown): UserErrorView | null {
  const record = asRecord(value);
  const code = str(record?.code);
  if (!record || !code) {
    return null;
  }
  return {
    code,
    message: str(record.message, '操作失败，请稍后重试'),
    retryable: bool(record.retryable),
    details: safeRecord(record.details),
    source: optStr(record.source),
    timestamp: optStr(record.timestamp)
  };
}

function classifyNetworkError(error: unknown): RecognitionError {
  if (error instanceof Error) {
    if (error.name === 'AbortError' || error.name === 'TimeoutError') {
      return { kind: 'TIMEOUT', message: '请求超时，请检查网络后重试', retryable: true, source: 'client' };
    }
    const code = (error as Error & { cause?: { code?: string } }).cause?.code ?? '';
    if (code === 'ECONNREFUSED') {
      return {
        kind: 'CONNECTION_REFUSED',
        message: '连接被拒绝：后端尚未启动或不可达',
        retryable: true,
        source: 'client'
      };
    }
    return { kind: 'REQUEST_FAILED', message: error.message, retryable: true, source: 'client' };
  }
  return { kind: 'UNKNOWN', message: String(error), retryable: false, source: 'client' };
}

/** 按 HTTP 状态与业务 code 逐类给出可读提示，保留原始状态码与错误码 */
function describeHttpError(
  status: number,
  body: Record<string, unknown> | null,
  retryAfterSeconds: number | null
): RecognitionError {
  const code = typeof body?.code === 'string' ? body.code : `HTTP_${status}`;
  const serverMessage = typeof body?.message === 'string' ? body.message : '';
  const suffix = `（HTTP ${status} / ${code}）`;
  const retryable = typeof body?.retryable === 'boolean'
    ? body.retryable
    : (status === 429 || status === 502 || status === 503 || status === 504);
  const details = safeRecord(body?.details);
  const source = optStr(body?.source);
  const timestamp = optStr(body?.timestamp);
  const withMeta = (message: string): RecognitionError => ({
    kind: code, message, retryable, details, source, timestamp
  });

  switch (status) {
    case 400:
      return withMeta(`${serverMessage || '请求参数不合法或校验未通过'}${suffix}`);
    case 403:
      return withMeta(`${serverMessage || '授权不可用或无权执行该操作'}${suffix}`);
    case 404:
      return withMeta(`${serverMessage || '资源不存在、已过期或不属于当前用户'}${suffix}`);
    case 409:
      return withMeta(`${serverMessage || '任务当前状态不允许确认'}${suffix}`);
    case 429: {
      const wait = retryAfterSeconds !== null ? `，建议等待 ${retryAfterSeconds} 秒后重试` : '';
      return withMeta(`${serverMessage || '请求过于频繁或队列已满'}${wait}${suffix}`);
    }
    case 503:
      return withMeta(`${serverMessage || '服务暂不可用，请稍后重试'}${suffix}`);
    default:
      return withMeta(`${serverMessage || '请求失败'}${suffix}`);
  }
}

function parseCandidate(value: unknown): RecognitionCandidate | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const candidateId = str(record.candidateId);
  if (!candidateId) {
    return null;
  }
  return {
    candidateId,
    title: str(record.title, '（无标题）'),
    artists: strArray(record.artists),
    album: optStr(record.album),
    durationMs: optNum(record.durationMs),
    candidateReleaseHint: optStr(record.candidateReleaseHint),
    confidence: optNum(record.confidence),
    externalIds: stringMap(record.externalIds),
    recordingId: optStr(record.recordingId)
  };
}


function parseWebContext(value: unknown): WebContextView | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const id = str(record.id);
  const pageTitle = str(record.pageTitle);
  const pageUrl = str(record.pageUrl);
  if (!id || !pageTitle || !pageUrl) {
    return null;
  }
  return {
    id,
    pageTitle,
    pageUrl,
    pageOrigin: str(record.pageOrigin),
    videoTitle: optStr(record.videoTitle),
    playbackPositionMs: optNum(record.playbackPositionMs),
    capturedAt: optStr(record.capturedAt),
    recordingId: optStr(record.recordingId),
    recordingTitle: optStr(record.recordingTitle),
    favorite: bool(record.favorite),
    createdAt: optStr(record.createdAt),
    updatedAt: optStr(record.updatedAt)
  };
}

function parseWebContextPage(value: unknown): WebContextPage | null {
  const record = asRecord(value);
  if (!record || !Array.isArray(record.items)) {
    return null;
  }
  const items: WebContextView[] = [];
  for (const raw of record.items) {
    const context = parseWebContext(raw);
    if (!context) {
      return null;
    }
    items.push(context);
  }
  return {
    items,
    page: num(record.page),
    size: num(record.size, 20),
    totalElements: num(record.totalElements, items.length),
    totalPages: num(record.totalPages, items.length > 0 ? 1 : 0)
  };
}

function parsePairing(value: unknown): ExtensionPairingView | null {
  const record = asRecord(value);
  const token = str(record?.token);
  if (!record || !token) {
    return null;
  }
  const endpoint = asRecord(record.extensionEndpoint);
  return {
    token,
    boundUserId: str(record.boundUserId),
    extensionEndpoint: {
      available: bool(endpoint?.available),
      statusPath: str(endpoint?.statusPath)
    }
  };
}

function parseServiceStatus(value: unknown): ServiceStatusView | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const database = asRecord(record.database);
  const preview = asRecord(record.preview);
  const argos = asRecord(record.argosModel);
  if (!database || !preview || !argos) {
    return null;
  }
  return {
    backend: str(record.backend, 'UNKNOWN'),
    database: { status: str(database.status, 'UNKNOWN'), detail: str(database.detail) },
    preview: {
      enabled: bool(preview.enabled),
      detail: str(preview.detail),
      complianceDetail: optStr(preview.complianceDetail)
    },
    argosModel: {
      available: bool(argos.available),
      reason: optStr(argos.reason),
      detail: optStr(argos.detail),
      sampleSourceLanguage: str(argos.sampleSourceLanguage),
      sampleTargetLanguage: str(argos.sampleTargetLanguage)
    },
    extensionPairingConfigured: bool(record.extensionPairingConfigured),
    checkedAt: optStr(record.checkedAt)
  };
}

function parseTask(value: unknown): RecognitionTask | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const recognitionId = str(record.recognitionId);
  const status = str(record.status);
  if (!recognitionId || !status) {
    return null;
  }
  const rawError = asRecord(record.error);
  return {
    recognitionId,
    status: status as RecognitionStatus,
    inputType: str(record.inputType),
    clipId: optStr(record.clipId),
    requestedAt: optStr(record.requestedAt),
    startedAt: optStr(record.startedAt),
    finishedAt: optStr(record.finishedAt),
    expiresAt: optStr(record.expiresAt),
    providerId: optStr(record.providerId),
    mock: bool(record.mock),
    cacheHit: bool(record.cacheHit),
    stale: bool(record.stale),
    externalCalls: num(record.externalCalls),
    switches: num(record.switches),
    candidates: Array.isArray(record.candidates)
      ? record.candidates
          .map(parseCandidate)
          .filter((item): item is RecognitionCandidate => item !== null)
      : [],
    error: rawError
      ? {
          code: str(rawError.code, 'UNKNOWN'),
          message: str(rawError.message, '（无错误描述）'),
          retryable: bool(rawError.retryable),
          details: safeRecord(rawError.details),
          source: optStr(rawError.source),
          timestamp: optStr(rawError.timestamp)
        }
      : null
  };
}

function parseRecording(value: unknown): LibraryRecording | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const recordingId = str(record.recordingId);
  if (!recordingId) {
    return null;
  }
  return {
    recordingId,
    title: str(record.title, '（无标题）'),
    artists: strArray(record.artists),
    durationMs: optNum(record.durationMs),
    versionType: str(record.versionType, 'UNKNOWN'),
    externalIds: stringMap(record.externalIds)
  };
}

function parseWork(value: unknown): LibraryWork | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const workId = str(record.workId);
  if (!workId) {
    return null;
  }
  return {
    workId,
    title: str(record.title, '（无标题）'),
    language: optStr(record.language),
    localPlaceholder: bool(record.localPlaceholder)
  };
}

function parseLibraryItem(value: unknown): LibraryItem | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const recording = parseRecording(record.recording);
  const work = parseWork(record.work);
  if (!recording || !work) {
    // 契约要求 recording / work 必填；缺失时整体判为无效响应，不用前端数据补位
    return null;
  }
  const track = asRecord(record.releaseTrack);
  const release = asRecord(record.release);
  return {
    addedAt: optStr(record.addedAt),
    favorite: bool(record.favorite),
    source: optStr(record.source),
    recording,
    work,
    releaseTrack: track
      ? {
          releaseTrackId: str(track.releaseTrackId),
          discNumber: num(track.discNumber),
          trackNumber: num(track.trackNumber),
          position: num(track.position),
          durationMs: optNum(track.durationMs)
        }
      : null,
    release: release
      ? {
          releaseId: str(release.releaseId),
          title: str(release.title, '（无标题）'),
          releaseDate: optStr(release.releaseDate),
          country: optStr(release.country),
          status: optStr(release.status),
          mediumFormat: optStr(release.mediumFormat),
          isLocalPlaceholder: bool(release.isLocalPlaceholder)
        }
      : null
  };
}

function parseLibraryPage(body: Record<string, unknown> | null, fallbackPage: number,
                           fallbackSize: number): LibraryPage | null {
  const rawItems = Array.isArray(body?.items) ? body.items : null;
  if (!rawItems) {
    return null;
  }
  const items: LibraryItem[] = [];
  for (const raw of rawItems) {
    const item = parseLibraryItem(raw);
    if (!item) {
      return null;
    }
    items.push(item);
  }
  return {
    items,
    page: num(body?.page, fallbackPage),
    size: num(body?.size, fallbackSize),
    totalElements: num(body?.totalElements, items.length),
    totalPages: num(body?.totalPages, items.length > 0 ? 1 : 0)
  };
}

function parseReleaseTrack(value: unknown): LibraryReleaseTrack | null {
  const track = asRecord(value);
  if (!track) {
    return null;
  }
  return {
    releaseTrackId: str(track.releaseTrackId),
    discNumber: num(track.discNumber),
    trackNumber: num(track.trackNumber),
    position: num(track.position),
    durationMs: optNum(track.durationMs)
  };
}

function parseRelease(value: unknown): LibraryRelease | null {
  const release = asRecord(value);
  if (!release) {
    return null;
  }
  return {
    releaseId: str(release.releaseId),
    title: str(release.title, '（无标题）'),
    releaseDate: optStr(release.releaseDate),
    country: optStr(release.country),
    status: optStr(release.status),
    mediumFormat: optStr(release.mediumFormat),
    isLocalPlaceholder: bool(release.isLocalPlaceholder)
  };
}

function parseHistoryItem(value: unknown): RecognitionHistoryItem | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const id = str(record.id);
  const recognitionId = str(record.recognitionId);
  const status = str(record.status);
  if (!id || !recognitionId || !status) {
    return null;
  }
  return {
    id,
    recognitionId,
    status,
    title: optStr(record.title),
    artists: strArray(record.artists),
    album: optStr(record.album),
    recordingId: optStr(record.recordingId),
    providerId: optStr(record.providerId),
    errorCode: optStr(record.errorCode),
    recognizedAt: optStr(record.recognizedAt),
    error: parseUserError(record.error)
  };
}

function parsePlaylistSummary(value: unknown): PlaylistSummary | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const playlistId = str(record.playlistId);
  if (!playlistId) {
    return null;
  }
  return {
    playlistId,
    title: str(record.title, '（无标题）'),
    itemCount: num(record.itemCount),
    createdAt: optStr(record.createdAt),
    updatedAt: optStr(record.updatedAt)
  };
}

function parsePlaylistItem(value: unknown): PlaylistSongItem | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const playlistItemId = str(record.playlistItemId);
  const recording = parseRecording(record.recording);
  const work = parseWork(record.work);
  if (!playlistItemId || !recording || !work) {
    return null;
  }
  return {
    playlistItemId,
    addedAt: optStr(record.addedAt),
    sortKey: str(record.sortKey),
    favorite: bool(record.favorite),
    source: optStr(record.source),
    recording,
    work,
    releaseTrack: parseReleaseTrack(record.releaseTrack),
    release: parseRelease(record.release)
  };
}

function parseVariantLines(value: unknown): VariantLyricLine[] | null {
  if (!Array.isArray(value)) {
    return [];
  }
  const lines: VariantLyricLine[] = [];
  for (const raw of value) {
    const line = asRecord(raw);
    if (!line || typeof line.text !== 'string' || typeof line.lineNo !== 'number') {
      return null;
    }
    const start = line.startMs;
    const end = line.endMs;
    if (start !== null && start !== undefined && typeof start !== 'number') {
      return null;
    }
    if (end !== null && end !== undefined && typeof end !== 'number') {
      return null;
    }
    lines.push({
      lineNo: line.lineNo,
      startMs: typeof start === 'number' ? start : null,
      endMs: typeof end === 'number' ? end : null,
      text: line.text
    });
  }
  return lines;
}

function parseLyricsVariant(value: unknown): LyricsVariantView | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const recordingId = str(record.recordingId);
  const kind = str(record.kind);
  if (!recordingId || !kind || typeof record.available !== 'boolean') {
    return null;
  }
  const lines = parseVariantLines(record.lines);
  if (!lines) {
    return null;
  }
  return {
    available: record.available,
    recordingId,
    kind,
    language: optStr(record.language),
    provider: optStr(record.provider),
    scheme: optStr(record.scheme),
    sourceLyricsId: optStr(record.sourceLyricsId),
    plainText: optStr(record.plainText),
    synced: bool(record.synced),
    lines,
    partial: bool(record.partial),
    failedLineNos: Array.isArray(record.failedLineNos)
      ? record.failedLineNos.filter((item): item is number => typeof item === 'number')
      : [],
    reason: optStr(record.reason),
    detail: optStr(record.detail),
    retryAfterSeconds: optNum(record.retryAfterSeconds),
    cached: bool(record.cached),
    error: parseUserError(record.error),
    persisted: bool(record.persisted, true),
    persistenceError: parseUserError(record.persistenceError)
  };
}

function parseLyricsDraft(value: unknown): LyricsDraftView | null {
  const record = asRecord(value);
  const draftId = str(record?.draftId);
  const type = str(record?.type);
  const status = str(record?.status);
  const content = typeof record?.content === 'string' ? record.content : null;
  if (!record || !draftId || !type || !status || content === null) {
    return null;
  }
  return {
    draftId,
    recordingId: optStr(record.recordingId),
    type,
    status,
    content,
    targetLanguage: str(record.targetLanguage),
    providerId: str(record.providerId),
    model: optStr(record.model),
    theme: str(record.theme),
    mood: optStr(record.mood),
    style: optStr(record.style),
    structure: optStr(record.structure),
    createdAt: optStr(record.createdAt),
    updatedAt: optStr(record.updatedAt)
  };
}

function parseSettings(value: unknown): SettingsView | null {
  const record = asRecord(value);
  const lyrics = asRecord(record?.lyrics);
  if (!record || !lyrics) {
    return null;
  }
  const language = str(lyrics.language);
  if (!language) {
    return null;
  }
  const rawProviders = Array.isArray(record.providers) ? record.providers : [];
  const providers: ProviderConfigView[] = [];
  for (const raw of rawProviders) {
    const provider = asRecord(raw);
    const providerId = str(provider?.providerId);
    if (!provider || !providerId) {
      return null;
    }
    providers.push({
      providerId,
      capability: str(provider.capability),
      enabled: bool(provider.enabled),
      priority: num(provider.priority),
      configReady: bool(provider.configReady),
      missingConfigItems: strArray(provider.missingConfigItems),
      runtimeDisabled: bool(provider.runtimeDisabled),
      runtimeDisableReason: optStr(provider.runtimeDisableReason)
    });
  }
  const rawTranslation = asRecord(record.translation);
  const translation: TranslationSettingsView = {
    provider: str(rawTranslation?.provider, 'argos') || 'argos',
    targetLanguage: str(rawTranslation?.targetLanguage, 'zh-CN') || 'zh-CN',
    deeplKeyConfigured: bool(rawTranslation?.deeplKeyConfigured)
  };
  const rawAi = asRecord(record.aiLyrics);
  const aiLyrics: AiLyricsSettingsView = {
    enabled: bool(rawAi?.enabled),
    provider: str(rawAi?.provider, 'openai-compatible') || 'openai-compatible',
    model: optStr(rawAi?.model),
    baseUrl: optStr(rawAi?.baseUrl),
    apiKeyConfigured: bool(rawAi?.apiKeyConfigured),
    providerReady: bool(rawAi?.providerReady),
    providerEnabled: bool(rawAi?.providerEnabled),
    missingConfigItems: strArray(rawAi?.missingConfigItems)
  };
  const rawRecognition = asRecord(record.recognition);
  const recognition: RecognitionSettingsView = {
    apiKeyConfigured: bool(rawRecognition?.apiKeyConfigured),
    providerReady: bool(rawRecognition?.providerReady),
    providerEnabled: bool(rawRecognition?.providerEnabled),
    missingConfigItems: strArray(rawRecognition?.missingConfigItems)
  };
  const rawAcrCloud = asRecord(record.acrCloud);
  const acrCloud: AcrCloudSettingsView = {
    enabled: bool(rawAcrCloud?.enabled),
    configReady: bool(rawAcrCloud?.configReady),
    accessKeyConfigured: bool(rawAcrCloud?.accessKeyConfigured),
    accessSecretConfigured: bool(rawAcrCloud?.accessSecretConfigured),
    host: optStr(rawAcrCloud?.host),
    missingConfigItems: strArray(rawAcrCloud?.missingConfigItems)
  };
  return {
    lyrics: { language, preferSynced: bool(lyrics.preferSynced, true) },
    translation,
    aiLyrics,
    recognition,
    acrCloud,
    providers
  };
}

function parseRecordingSources(value: unknown): RecordingSourcesView | null {
  const record = asRecord(value);
  const recordingId = str(record?.recordingId);
  if (!record || !recordingId) {
    return null;
  }
  const rawSources = Array.isArray(record.downloadSources) ? record.downloadSources : [];
  const downloadSources: RecordingDownloadSource[] = [];
  for (const raw of rawSources) {
    const source = asRecord(raw);
    const sourceId = str(source?.sourceId);
    const providerId = str(source?.providerId);
    const fileName = str(source?.fileName);
    const format = str(source?.format);
    if (!source || !sourceId || !providerId || !fileName || !format) {
      return null;
    }
    downloadSources.push({
      sourceId,
      providerId,
      providerName: str(source.providerName, providerId),
      capability: str(source.capability, 'DOWNLOAD'),
      title: str(source.title, '（无标题）'),
      artists: strArray(source.artists),
      album: optStr(source.album),
      fileName,
      format,
      mimeType: optStr(source.mimeType),
      sizeBytes: optNum(source.sizeBytes),
      quality: optStr(source.quality),
      license: optStr(source.license),
      licenseUrl: optStr(source.licenseUrl),
      pageUrl: optStr(source.pageUrl)
    });
  }
  const rawCapabilities = Array.isArray(record.capabilities) ? record.capabilities : [];
  const capabilities: RecordingSourceCapability[] = [];
  for (const raw of rawCapabilities) {
    const capability = asRecord(raw);
    const name = str(capability?.capability);
    if (!capability || !name) {
      return null;
    }
    capabilities.push({
      capability: name,
      available: bool(capability.available),
      reason: optStr(capability.reason),
      detail: optStr(capability.detail),
      url: optStr(capability.url),
      error: parseUserError(capability.error)
    });
  }
  return {
    recordingId,
    downloadAvailable: bool(record.downloadAvailable),
    downloadUnavailableReason: optStr(record.downloadUnavailableReason),
    downloadUnavailableDetail: optStr(record.downloadUnavailableDetail),
    retryAfterSeconds: optNum(record.retryAfterSeconds),
    downloadSources,
    capabilities,
    error: parseUserError(record.error)
  };
}

function parseDownloadTask(value: unknown): DownloadTaskView | null {
  const record = asRecord(value);
  const taskId = str(record?.taskId);
  const recordingId = str(record?.recordingId);
  const status = str(record?.status);
  if (!record || !taskId || !recordingId || !status) {
    return null;
  }
  return {
    taskId,
    recordingId,
    providerId: str(record.providerId),
    sourceId: str(record.sourceId),
    fileName: str(record.fileName),
    format: str(record.format),
    mimeType: optStr(record.mimeType),
    expectedSizeBytes: optNum(record.expectedSizeBytes),
    bytesDownloaded: num(record.bytesDownloaded),
    totalBytes: optNum(record.totalBytes),
    license: optStr(record.license),
    licenseUrl: optStr(record.licenseUrl),
    pageUrl: optStr(record.pageUrl),
    status,
    errorCode: optStr(record.errorCode),
    errorMessage: optStr(record.errorMessage),
    deduplicated: bool(record.deduplicated),
    createdAt: optStr(record.createdAt),
    startedAt: optStr(record.startedAt),
    finishedAt: optStr(record.finishedAt),
    error: parseUserError(record.error)
  };
}

function parseLyrics(value: unknown): LyricsView | null {
  const record = asRecord(value);
  if (!record) {
    return null;
  }
  const recordingId = str(record.recordingId);
  if (!recordingId || typeof record.available !== 'boolean') {
    return null;
  }
  const rawLines = Array.isArray(record.lines) ? record.lines : [];
  const lines: LyricLineView[] = [];
  for (const raw of rawLines) {
    const line = asRecord(raw);
    if (!line || typeof line.startMs !== 'number' || typeof line.text !== 'string') {
      return null;
    }
    lines.push({
      lineNo: num(line.lineNo),
      startMs: line.startMs,
      endMs: optNum(line.endMs),
      text: line.text
    });
  }
  return {
    available: record.available,
    recordingId,
    lyricsId: optStr(record.lyricsId),
    source: optStr(record.source),
    sourceRecordId: optStr(record.sourceRecordId),
    language: optStr(record.language),
    plainText: optStr(record.plainText),
    synced: bool(record.synced),
    lines,
    reason: optStr(record.reason),
    detail: optStr(record.detail),
    retryAfterSeconds: optNum(record.retryAfterSeconds),
    error: parseUserError(record.error),
    persisted: bool(record.persisted, true),
    persistenceError: parseUserError(record.persistenceError)
  };
}

export interface FavoriteOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  recordingId: string | null;
  favorite: boolean | null;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface SimpleOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  error: RecognitionError | null;
  unauthorized: boolean;
}

export interface RecognitionHistoryItem {
  id: string;
  recognitionId: string;
  status: string;
  title: string | null;
  artists: string[];
  album: string | null;
  recordingId: string | null;
  providerId: string | null;
  errorCode: string | null;
  recognizedAt: string | null;
  error: UserErrorView | null;
}

export interface RecognitionHistoryPage {
  items: RecognitionHistoryItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface RecognitionHistoryOutcome extends SimpleOutcome {
  page: RecognitionHistoryPage | null;
}

export interface PlaylistSummary {
  playlistId: string;
  title: string;
  itemCount: number;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface PlaylistListOutcome extends SimpleOutcome {
  items: PlaylistSummary[] | null;
}

export interface PlaylistSummaryOutcome extends SimpleOutcome {
  playlist: PlaylistSummary | null;
}

export interface PlaylistSongItem {
  playlistItemId: string;
  addedAt: string | null;
  sortKey: string;
  favorite: boolean;
  source: string | null;
  recording: LibraryRecording;
  work: LibraryWork;
  releaseTrack: LibraryReleaseTrack | null;
  release: LibraryRelease | null;
}

export interface PlaylistItemsPage {
  playlistId: string;
  title: string;
  items: PlaylistSongItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface PlaylistItemsOutcome extends SimpleOutcome {
  page: PlaylistItemsPage | null;
}

export interface PlaylistAddOutcome extends SimpleOutcome {
  playlistItemId: string | null;
  recordingId: string | null;
  added: boolean | null;
}

export interface LyricsPreference {
  language: string;
  preferSynced: boolean;
}

export interface ProviderConfigView {
  providerId: string;
  capability: string;
  enabled: boolean;
  priority: number;
  configReady: boolean;
  missingConfigItems: string[];
  runtimeDisabled: boolean;
  runtimeDisableReason: string | null;
}

export interface TranslationSettingsView {
  provider: string;
  targetLanguage: string;
  deeplKeyConfigured: boolean;
}

export interface TranslationSettingsUpdate {
  provider?: string;
  targetLanguage?: string;
  deeplApiKey?: string;
}

export interface AiLyricsSettingsView {
  enabled: boolean;
  provider: string;
  model: string | null;
  baseUrl: string | null;
  apiKeyConfigured: boolean;
  providerReady: boolean;
  providerEnabled: boolean;
  missingConfigItems: string[];
}

export interface AiLyricsSettingsUpdate {
  enabled?: boolean;
  baseUrl?: string;
  model?: string;
  apiKey?: string;
}

export interface RecognitionSettingsView {
  apiKeyConfigured: boolean;
  providerReady: boolean;
  providerEnabled: boolean;
  missingConfigItems: string[];
}

export interface AcrCloudSettingsView {
  enabled: boolean;
  configReady: boolean;
  accessKeyConfigured: boolean;
  accessSecretConfigured: boolean;
  host: string | null;
  missingConfigItems: string[];
}

export interface AcrCloudSettingsUpdate {
  accessKey?: string;
  accessSecret?: string;
  host?: string;
}

export interface RecognitionSettingsUpdate {
  apiKey?: string;
  acrCloud?: AcrCloudSettingsUpdate;
}

export interface SettingsView {
  lyrics: LyricsPreference;
  translation: TranslationSettingsView;
  aiLyrics: AiLyricsSettingsView;
  recognition: RecognitionSettingsView;
  acrCloud?: AcrCloudSettingsView;
  providers: ProviderConfigView[];
}

export interface SettingsOutcome extends SimpleOutcome {
  settings: SettingsView | null;
}

export interface ProviderConfigUpdate {
  providerId: string;
  enabled: boolean;
  priority: number;
}

export interface LyricLineView {
  lineNo: number;
  startMs: number;
  endMs: number | null;
  text: string;
}

export interface LyricsView {
  available: boolean;
  recordingId: string;
  lyricsId: string | null;
  source: string | null;
  sourceRecordId: string | null;
  language: string | null;
  plainText: string | null;
  synced: boolean;
  lines: LyricLineView[];
  reason: string | null;
  detail: string | null;
  retryAfterSeconds: number | null;
  error: UserErrorView | null;
  persisted: boolean;
  persistenceError: UserErrorView | null;
}

export interface LyricsOutcome extends SimpleOutcome {
  lyrics: LyricsView | null;
}

export interface VariantLyricLine {
  lineNo: number;
  startMs: number | null;
  endMs: number | null;
  text: string;
}

export interface LyricsVariantView {
  available: boolean;
  recordingId: string;
  kind: string;
  language: string | null;
  provider: string | null;
  scheme: string | null;
  sourceLyricsId: string | null;
  plainText: string | null;
  synced: boolean;
  lines: VariantLyricLine[];
  partial: boolean;
  failedLineNos: number[];
  reason: string | null;
  detail: string | null;
  retryAfterSeconds: number | null;
  cached: boolean;
  error: UserErrorView | null;
  persisted: boolean;
  persistenceError: UserErrorView | null;
}

export interface LyricsVariantOutcome extends SimpleOutcome {
  variant: LyricsVariantView | null;
}

export interface LyricsVariantsView {
  translation: LyricsVariantView | null;
  transliteration: LyricsVariantView | null;
}

export interface LyricsVariantsOutcome extends SimpleOutcome {
  variants: LyricsVariantsView | null;
}

export interface LyricsDraftView {
  draftId: string;
  recordingId: string | null;
  type: string;
  status: string;
  content: string;
  targetLanguage: string;
  providerId: string;
  model: string | null;
  theme: string;
  mood: string | null;
  style: string | null;
  structure: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface LyricsDraftPage {
  items: LyricsDraftView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface LyricsDraftOutcome extends SimpleOutcome {
  draft: LyricsDraftView | null;
}

export interface LyricsDraftListOutcome extends SimpleOutcome {
  page: LyricsDraftPage | null;
}

export interface LyricsDraftGenerateInput {
  recordingId?: string | null;
  theme: string;
  targetLanguage: string;
  mood?: string | null;
  style?: string | null;
  structure?: string | null;
}

/**
 * 识曲与曲库的主进程客户端：令牌只在此处附加，渲染进程只拿到投影后的结果。
 * 所有请求都设置超时；401 统一失效本地会话。
 */
export class RecognitionClient {
  constructor(
    private readonly store: ConfigStore,
    private readonly auth: AuthManager,
    private readonly log: (message: string) => void
  ) {}

  async submit(clipId: string, consentId: string): Promise<RecognitionSubmitOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(clipId)) {
      return this.submitFail({ kind: 'VALIDATION_FAILED', message: 'clipId 不是合法 UUID' }, null, Date.now() - startedAt);
    }
    if (!UUID_PATTERN.test(consentId)) {
      return this.submitFail(
        { kind: 'VALIDATION_FAILED', message: 'consentId 不是合法 UUID' },
        null,
        Date.now() - startedAt
      );
    }

    const sent = await this.send('POST', RECOGNITION_PATH, {
      inputType: 'RAW_AUDIO',
      clipId,
      consentId
    });
    if (sent.kind === 'no-token') {
      return this.submitFail({ kind: 'UNAUTHENTICATED', message: '请先登录' }, 401, Date.now() - startedAt, true);
    }
    if (sent.kind === 'network') {
      this.log(`提交识曲网络失败：${sent.error.kind} ${sent.error.message}`);
      return this.submitFail(sent.error, null, sent.durationMs);
    }
    if (sent.statusCode === 401) {
      return this.submitFail(
        { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' },
        401,
        sent.durationMs,
        true
      );
    }
    const body = asRecord(parseJson(sent.text));
    if (sent.statusCode !== 200 && sent.statusCode !== 202) {
      const error = describeHttpError(sent.statusCode, body, sent.retryAfterSeconds);
      this.log(`提交识曲失败 HTTP ${sent.statusCode} code=${error.kind}`);
      return this.submitFail(error, sent.statusCode, sent.durationMs);
    }
    const recognitionId = str(body?.recognitionId);
    if (!recognitionId) {
      return this.submitFail(
        { kind: 'INVALID_RESPONSE', message: '提交响应缺少 recognitionId' },
        sent.statusCode,
        sent.durationMs
      );
    }
    const submit: RecognitionSubmitResult = {
      recognitionId,
      status: str(body?.status, 'PENDING'),
      inputType: str(body?.inputType, 'RAW_AUDIO'),
      deduplicated: bool(body?.deduplicated),
      requestedAt: optStr(body?.requestedAt),
      expiresAt: optStr(body?.expiresAt),
      pollAfterMs: num(body?.pollAfterMs, 1000),
      pollUrl: str(body?.pollUrl, `${RECOGNITION_PATH}/${recognitionId}`)
    };
    this.log(
      `识曲任务已提交 recognitionId=${submit.recognitionId} status=${submit.status} deduplicated=${submit.deduplicated}`
    );
    return {
      ok: true,
      statusCode: sent.statusCode,
      durationMs: sent.durationMs,
      submit,
      error: null,
      unauthorized: false
    };
  }

  async get(recognitionId: string): Promise<RecognitionQueryOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(recognitionId)) {
      return {
        ok: false,
        statusCode: null,
        durationMs: Date.now() - startedAt,
        task: null,
        error: { kind: 'VALIDATION_FAILED', message: 'recognitionId 不是合法 UUID' },
        unauthorized: false
      };
    }
    const sent = await this.send('GET', `${RECOGNITION_PATH}/${recognitionId}`);
    if (sent.kind === 'no-token') {
      return {
        ok: false,
        statusCode: 401,
        durationMs: Date.now() - startedAt,
        task: null,
        error: { kind: 'UNAUTHENTICATED', message: '请先登录' },
        unauthorized: true
      };
    }
    if (sent.kind === 'network') {
      return {
        ok: false,
        statusCode: null,
        durationMs: sent.durationMs,
        task: null,
        error: sent.error,
        unauthorized: false
      };
    }
    if (sent.statusCode === 401) {
      return {
        ok: false,
        statusCode: 401,
        durationMs: sent.durationMs,
        task: null,
        error: { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' },
        unauthorized: true
      };
    }
    if (sent.statusCode !== 200) {
      const error = describeHttpError(sent.statusCode, asRecord(parseJson(sent.text)), sent.retryAfterSeconds);
      return {
        ok: false,
        statusCode: sent.statusCode,
        durationMs: sent.durationMs,
        task: null,
        error,
        unauthorized: false
      };
    }
    const task = parseTask(parseJson(sent.text));
    if (!task) {
      return {
        ok: false,
        statusCode: sent.statusCode,
        durationMs: sent.durationMs,
        task: null,
        error: { kind: 'INVALID_RESPONSE', message: '查询响应缺少 recognitionId/status' },
        unauthorized: false
      };
    }
    this.log(
      `识曲任务查询 recognitionId=${task.recognitionId} status=${task.status} candidates=${task.candidates.length} provider=${task.providerId ?? 'none'}`
    );
    return {
      ok: true,
      statusCode: sent.statusCode,
      durationMs: sent.durationMs,
      task,
      error: null,
      unauthorized: false
    };
  }

  async confirm(
    recognitionId: string,
    candidateId: string,
    addToLibrary: boolean
  ): Promise<RecognitionConfirmOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(recognitionId)) {
      return this.confirmFail(
        { kind: 'VALIDATION_FAILED', message: 'recognitionId 不是合法 UUID' },
        null,
        Date.now() - startedAt
      );
    }
    if (!UUID_PATTERN.test(candidateId)) {
      return this.confirmFail(
        { kind: 'VALIDATION_FAILED', message: 'candidateId 不是合法 UUID' },
        null,
        Date.now() - startedAt
      );
    }
    const sent = await this.send('POST', `${RECOGNITION_PATH}/${recognitionId}/confirm`, {
      candidateId,
      addToLibrary
    });
    if (sent.kind === 'no-token') {
      return this.confirmFail({ kind: 'UNAUTHENTICATED', message: '请先登录' }, 401, Date.now() - startedAt, true);
    }
    if (sent.kind === 'network') {
      this.log(`确认候选网络失败：${sent.error.kind} ${sent.error.message}`);
      return this.confirmFail(sent.error, null, sent.durationMs);
    }
    if (sent.statusCode === 401) {
      return this.confirmFail(
        { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' },
        401,
        sent.durationMs,
        true
      );
    }
    const body = asRecord(parseJson(sent.text));
    if (sent.statusCode !== 200) {
      const error = describeHttpError(sent.statusCode, body, sent.retryAfterSeconds);
      this.log(`确认候选失败 HTTP ${sent.statusCode} code=${error.kind}`);
      return this.confirmFail(error, sent.statusCode, sent.durationMs);
    }
    const recordingId = str(body?.recordingId);
    if (!recordingId) {
      return this.confirmFail(
        { kind: 'INVALID_RESPONSE', message: '确认响应缺少 recordingId' },
        sent.statusCode,
        sent.durationMs
      );
    }
    const result: RecognitionConfirmResult = {
      recognitionId: str(body?.recognitionId, recognitionId),
      candidateId: str(body?.candidateId, candidateId),
      recordingId,
      addedToLibrary: bool(body?.addedToLibrary),
      confirmedAt: optStr(body?.confirmedAt)
    };
    this.log(
      `候选已确认 recognitionId=${result.recognitionId} candidateId=${result.candidateId} recordingId=${result.recordingId} addedToLibrary=${result.addedToLibrary}`
    );
    return {
      ok: true,
      statusCode: sent.statusCode,
      durationMs: sent.durationMs,
      result,
      error: null,
      unauthorized: false
    };
  }

  async listLibrary(page: number, size: number): Promise<LibraryOutcome> {
    const startedAt = Date.now();
    if (!Number.isInteger(page) || page < 0) {
      return this.libraryFail({ kind: 'VALIDATION_FAILED', message: 'page 必须是非负整数' }, null, Date.now() - startedAt);
    }
    if (!Number.isInteger(size) || size < 1 || size > 100) {
      return this.libraryFail({ kind: 'VALIDATION_FAILED', message: 'size 必须是 1–100 的整数' }, null, Date.now() - startedAt);
    }
    const sent = await this.send('GET', `${LIBRARY_PATH}?page=${page}&size=${size}`);
    if (sent.kind === 'no-token') {
      return this.libraryFail({ kind: 'UNAUTHENTICATED', message: '请先登录' }, 401, Date.now() - startedAt, true);
    }
    if (sent.kind === 'network') {
      this.log(`曲库请求网络失败：${sent.error.kind} ${sent.error.message}`);
      return this.libraryFail(sent.error, null, sent.durationMs);
    }
    if (sent.statusCode === 401) {
      return this.libraryFail(
        { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' },
        401,
        sent.durationMs,
        true
      );
    }
    const body = asRecord(parseJson(sent.text));
    if (sent.statusCode !== 200) {
      const error = describeHttpError(sent.statusCode, body, sent.retryAfterSeconds);
      this.log(`曲库请求失败 HTTP ${sent.statusCode} code=${error.kind}`);
      return this.libraryFail(error, sent.statusCode, sent.durationMs);
    }
    const rawItems = Array.isArray(body?.items) ? body.items : null;
    if (!rawItems) {
      return this.libraryFail(
        { kind: 'INVALID_RESPONSE', message: '曲库响应缺少 items 数组' },
        sent.statusCode,
        sent.durationMs
      );
    }
    const items: LibraryItem[] = [];
    for (const raw of rawItems) {
      const item = parseLibraryItem(raw);
      if (!item) {
        return this.libraryFail(
          { kind: 'INVALID_RESPONSE', message: '曲库条目缺少必填的 recording/work 层' },
          sent.statusCode,
          sent.durationMs
        );
      }
      items.push(item);
    }
    const libraryPage: LibraryPage = {
      items,
      page: num(body?.page, page),
      size: num(body?.size, size),
      totalElements: num(body?.totalElements, items.length),
      totalPages: num(body?.totalPages, items.length > 0 ? 1 : 0)
    };
    this.log(
      `曲库查询 page=${libraryPage.page} size=${libraryPage.size} items=${items.length} totalElements=${libraryPage.totalElements}`
    );
    return {
      ok: true,
      statusCode: sent.statusCode,
      durationMs: sent.durationMs,
      page: libraryPage,
      error: null,
      unauthorized: false
    };
  }

  async getLibraryRecording(recordingId: string): Promise<LibraryDetailOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(recordingId)) {
      return this.libraryDetailFail(
        { kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null,
        Date.now() - startedAt
      );
    }
    const sent = await this.send('GET', `${LIBRARY_PATH}/${recordingId}`);
    if (sent.kind === 'no-token') {
      return this.libraryDetailFail({ kind: 'UNAUTHENTICATED', message: '请先登录' }, 401, Date.now() - startedAt, true);
    }
    if (sent.kind === 'network') {
      this.log(`曲目详情请求网络失败：${sent.error.kind} ${sent.error.message}`);
      return this.libraryDetailFail(sent.error, null, sent.durationMs);
    }
    if (sent.statusCode === 401) {
      return this.libraryDetailFail(
        { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' },
        401,
        sent.durationMs,
        true
      );
    }
    const body = asRecord(parseJson(sent.text));
    if (sent.statusCode !== 200) {
      const error = describeHttpError(sent.statusCode, body, sent.retryAfterSeconds);
      this.log(`曲目详情请求失败 HTTP ${sent.statusCode} code=${error.kind}`);
      return this.libraryDetailFail(error, sent.statusCode, sent.durationMs);
    }
    const item = parseLibraryItem(body);
    if (!item) {
      return this.libraryDetailFail(
        { kind: 'INVALID_RESPONSE', message: '曲目详情缺少必填的 recording/work 层' },
        sent.statusCode,
        sent.durationMs
      );
    }
    this.log(`曲目详情查询 recordingId=${recordingId} release=${item.release ? 'present' : 'null'}`);
    return {
      ok: true,
      statusCode: sent.statusCode,
      durationMs: sent.durationMs,
      item,
      error: null,
      unauthorized: false
    };
  }

  async importLocalRecording(input: LocalRecordingImportInput): Promise<LibraryImportOutcome> {
    const startedAt = Date.now();
    const invalid = (message: string): LibraryImportOutcome => ({
      ok: false, statusCode: null, durationMs: Date.now() - startedAt, item: null,
      error: { kind: 'VALIDATION_FAILED', message }, unauthorized: false
    });
    const title = typeof input?.title === 'string' ? input.title.trim() : '';
    if (!title) {
      return invalid('title 不能为空');
    }
    if (!Array.isArray(input.artists) || input.artists.some((item) => typeof item !== 'string')) {
      return invalid('artists 必须是字符串数组');
    }
    const result = await this.requestJson('POST', `${LIBRARY_PATH}/import`, {
      title,
      artists: input.artists,
      album: input.album,
      durationMs: input.durationMs
    });
    if (!result.ok) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, item: null,
        error: result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        unauthorized: result.unauthorized
      };
    }
    const item = parseLibraryItem(result.body);
    if (!item) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, item: null,
        error: { kind: 'INVALID_RESPONSE', message: '导入响应缺少必填的 recording/work 层' },
        unauthorized: false
      };
    }
    this.log(`本地音乐已导入曲库 recordingId=${item.recording.recordingId}`);
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      item, error: null, unauthorized: false
    };
  }

  async setFavorite(recordingId: string, favorite: boolean): Promise<FavoriteOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(recordingId)) {
      return { ...this.favoriteFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null, Date.now() - startedAt) };
    }
    const result = await this.requestJson(favorite ? 'PUT' : 'DELETE',
      `${LIBRARY_PATH}/${recordingId}/favorite`);
    if (!result.ok) {
      return this.favoriteFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    const id = str(result.body?.recordingId, recordingId);
    const value = bool(result.body?.favorite, favorite);
    this.log(`收藏状态更新 recordingId=${id} favorite=${value}`);
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      recordingId: id, favorite: value, error: null, unauthorized: false
    };
  }

  async removeFromLibrary(recordingId: string): Promise<SimpleOutcome> {
    if (!UUID_PATTERN.test(recordingId)) {
      return this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('DELETE', `${LIBRARY_PATH}/${recordingId}`);
    if (!result.ok) {
      return this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    this.log(`歌曲已移出曲库 recordingId=${recordingId}`);
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      error: null, unauthorized: false };
  }

  async listFavorites(page: number, size: number): Promise<LibraryOutcome> {
    const startedAt = Date.now();
    if (!Number.isInteger(page) || page < 0) {
      return this.libraryFail({ kind: 'VALIDATION_FAILED', message: 'page 必须是非负整数' },
        null, Date.now() - startedAt);
    }
    if (!Number.isInteger(size) || size < 1 || size > 100) {
      return this.libraryFail({ kind: 'VALIDATION_FAILED', message: 'size 必须是 1–100 的整数' },
        null, Date.now() - startedAt);
    }
    const result = await this.requestJson('GET', `${LIBRARY_PATH.replace('/recordings', '/favorites')}`
      + `?page=${page}&size=${size}`);
    if (!result.ok) {
      return this.libraryFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    const libraryPage = parseLibraryPage(result.body, page, size);
    if (!libraryPage) {
      return this.libraryFail({ kind: 'INVALID_RESPONSE', message: '收藏响应缺少 items 数组或必填层' },
        result.statusCode, result.durationMs);
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      page: libraryPage, error: null, unauthorized: false
    };
  }

  async listRecognitionHistory(page: number, size: number,
                               status?: string | null): Promise<RecognitionHistoryOutcome> {
    const startedAt = Date.now();
    if (!Number.isInteger(page) || page < 0) {
      return { ...this.historyFail({ kind: 'VALIDATION_FAILED', message: 'page 必须是非负整数' },
        null, Date.now() - startedAt) };
    }
    if (!Number.isInteger(size) || size < 1 || size > 100) {
      return { ...this.historyFail({ kind: 'VALIDATION_FAILED', message: 'size 必须是 1–100 的整数' },
        null, Date.now() - startedAt) };
    }
    const statusQuery = status ? `&status=${encodeURIComponent(status)}` : '';
    const result = await this.requestJson('GET',
      `/api/v1/recognition-history?page=${page}&size=${size}${statusQuery}`);
    if (!result.ok) {
      return this.historyFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    const rawItems = Array.isArray(result.body?.items) ? result.body.items : null;
    if (!rawItems) {
      return this.historyFail({ kind: 'INVALID_RESPONSE', message: '识别历史响应缺少 items 数组' },
        result.statusCode, result.durationMs);
    }
    const items: RecognitionHistoryItem[] = [];
    for (const raw of rawItems) {
      const item = parseHistoryItem(raw);
      if (!item) {
        return this.historyFail({ kind: 'INVALID_RESPONSE', message: '识别历史条目缺少必填字段' },
          result.statusCode, result.durationMs);
      }
      items.push(item);
    }
    const historyPage: RecognitionHistoryPage = {
      items,
      page: num(result.body?.page, page),
      size: num(result.body?.size, size),
      totalElements: num(result.body?.totalElements, items.length),
      totalPages: num(result.body?.totalPages, items.length > 0 ? 1 : 0)
    };
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      page: historyPage, error: null, unauthorized: false
    };
  }

  async listPlaylists(): Promise<PlaylistListOutcome> {
    const startedAt = Date.now();
    const result = await this.requestJson('GET', '/api/v1/playlists');
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), items: null };
    }
    const rawItems = Array.isArray(result.body?.items) ? result.body.items : null;
    if (!rawItems) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌单响应缺少 items 数组' },
        result.statusCode, result.durationMs), items: null };
    }
    const items: PlaylistSummary[] = [];
    for (const raw of rawItems) {
      const summary = parsePlaylistSummary(raw);
      if (!summary) {
        return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌单响应条目非法' },
          result.statusCode, result.durationMs), items: null };
      }
      items.push(summary);
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: Date.now() - startedAt,
      items, error: null, unauthorized: false
    };
  }

  async createPlaylist(title: string): Promise<PlaylistSummaryOutcome> {
    const result = await this.requestJson('POST', '/api/v1/playlists', { title });
    return this.playlistSummaryOutcome(result);
  }

  async renamePlaylist(playlistId: string, title: string): Promise<PlaylistSummaryOutcome> {
    if (!UUID_PATTERN.test(playlistId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'playlistId 不是合法 UUID' },
        null, 0), playlist: null };
    }
    const result = await this.requestJson('PATCH', `/api/v1/playlists/${playlistId}`, { title });
    return this.playlistSummaryOutcome(result);
  }

  async deletePlaylist(playlistId: string): Promise<SimpleOutcome> {
    if (!UUID_PATTERN.test(playlistId)) {
      return this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'playlistId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('DELETE', `/api/v1/playlists/${playlistId}`);
    if (!result.ok) {
      return this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      error: null, unauthorized: false };
  }

  async listPlaylistItems(playlistId: string, page: number,
                          size: number): Promise<PlaylistItemsOutcome> {
    if (!UUID_PATTERN.test(playlistId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'playlistId 不是合法 UUID' },
        null, 0), page: null };
    }
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: '分页参数非法' }, null, 0), page: null };
    }
    const result = await this.requestJson('GET',
      `/api/v1/playlists/${playlistId}/items?page=${page}&size=${size}`);
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), page: null };
    }
    const rawItems = Array.isArray(result.body?.items) ? result.body.items : null;
    if (!rawItems) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌单歌曲响应缺少 items 数组' },
        result.statusCode, result.durationMs), page: null };
    }
    const items: PlaylistSongItem[] = [];
    for (const raw of rawItems) {
      const item = parsePlaylistItem(raw);
      if (!item) {
        return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌单歌曲条目缺少必填层' },
          result.statusCode, result.durationMs), page: null };
      }
      items.push(item);
    }
    const pageView: PlaylistItemsPage = {
      playlistId: str(result.body?.playlistId, playlistId),
      title: str(result.body?.title, '（无标题）'),
      items,
      page: num(result.body?.page, page),
      size: num(result.body?.size, size),
      totalElements: num(result.body?.totalElements, items.length),
      totalPages: num(result.body?.totalPages, items.length > 0 ? 1 : 0)
    };
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      page: pageView, error: null, unauthorized: false
    };
  }

  async addPlaylistItem(playlistId: string, recordingId: string): Promise<PlaylistAddOutcome> {
    if (!UUID_PATTERN.test(playlistId) || !UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'playlistId 或 recordingId 不是合法 UUID' },
        null, 0), playlistItemId: null, recordingId: null, added: null };
    }
    const result = await this.requestJson('POST', `/api/v1/playlists/${playlistId}/items`, { recordingId });
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized),
        playlistItemId: null, recordingId: null, added: null };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      playlistItemId: optStr(result.body?.playlistItemId) ?? str(result.body?.playlistItemId),
      recordingId: optStr(result.body?.recordingId) ?? recordingId,
      added: bool(result.body?.added),
      error: null, unauthorized: false
    };
  }

  async removePlaylistItem(playlistId: string, recordingId: string): Promise<SimpleOutcome> {
    if (!UUID_PATTERN.test(playlistId) || !UUID_PATTERN.test(recordingId)) {
      return this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'playlistId 或 recordingId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('DELETE', `/api/v1/playlists/${playlistId}/items/${recordingId}`);
    if (!result.ok) {
      return this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      error: null, unauthorized: false };
  }

  async getRecordingSources(recordingId: string): Promise<RecordingSourcesOutcome> {
    const startedAt = Date.now();
    if (!UUID_PATTERN.test(recordingId)) {
      return {
        ok: false, statusCode: null, durationMs: Date.now() - startedAt, sources: null,
        error: { kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' }, unauthorized: false
      };
    }
    const result = await this.requestJson('GET', `/api/v1/recordings/${recordingId}/sources`);
    if (!result.ok) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, sources: null,
        error: result.error ?? { kind: 'UNKNOWN', message: '请求失败' }, unauthorized: result.unauthorized
      };
    }
    const sources = parseRecordingSources(result.body);
    if (!sources) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, sources: null,
        error: { kind: 'INVALID_RESPONSE', message: '来源响应格式非法' }, unauthorized: false
      };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      sources, error: null, unauthorized: false
    };
  }

  async createDownloadTask(recordingId: string, sourceId: string): Promise<DownloadTaskOutcome> {
    if (!UUID_PATTERN.test(recordingId) || typeof sourceId !== 'string' || !sourceId.trim()) {
      return this.downloadTaskFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 或 sourceId 不合法' }, null, 0);
    }
    const result = await this.requestJson('POST',
      `/api/v1/recordings/${recordingId}/downloads`, { sourceId: sourceId.trim() });
    return this.downloadTaskOutcome(result);
  }

  async getDownloadTask(taskId: string): Promise<DownloadTaskOutcome> {
    if (!UUID_PATTERN.test(taskId)) {
      return this.downloadTaskFail({ kind: 'VALIDATION_FAILED', message: 'taskId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('GET', `/api/v1/downloads/${taskId}`);
    return this.downloadTaskOutcome(result);
  }

  async listDownloadTasks(page: number, size: number): Promise<DownloadTaskListOutcome> {
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return {
        ok: false, statusCode: null, durationMs: 0, items: [], page, size, totalElements: 0, totalPages: 0,
        error: { kind: 'VALIDATION_FAILED', message: '分页参数非法' }, unauthorized: false
      };
    }
    const result = await this.requestJson('GET', `/api/v1/downloads?page=${page}&size=${size}`);
    if (!result.ok) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, items: [],
        page, size, totalElements: 0, totalPages: 0,
        error: result.error ?? { kind: 'UNKNOWN', message: '请求失败' }, unauthorized: result.unauthorized
      };
    }
    const rawItems = Array.isArray(result.body?.items) ? result.body.items : null;
    if (!rawItems) {
      return {
        ok: false, statusCode: result.statusCode, durationMs: result.durationMs, items: [],
        page, size, totalElements: 0, totalPages: 0,
        error: { kind: 'INVALID_RESPONSE', message: '下载任务响应缺少 items 数组' }, unauthorized: false
      };
    }
    const items: DownloadTaskView[] = [];
    for (const raw of rawItems) {
      const task = parseDownloadTask(raw);
      if (!task) {
        return {
          ok: false, statusCode: result.statusCode, durationMs: result.durationMs, items: [],
          page, size, totalElements: 0, totalPages: 0,
          error: { kind: 'INVALID_RESPONSE', message: '下载任务条目字段不完整' }, unauthorized: false
        };
      }
      items.push(task);
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs, items,
      page: num(result.body?.page, page), size: num(result.body?.size, size),
      totalElements: num(result.body?.totalElements, items.length),
      totalPages: num(result.body?.totalPages, items.length > 0 ? 1 : 0),
      error: null, unauthorized: false
    };
  }

  async cancelDownloadTask(taskId: string): Promise<DownloadTaskOutcome> {
    if (!UUID_PATTERN.test(taskId)) {
      return this.downloadTaskFail({ kind: 'VALIDATION_FAILED', message: 'taskId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('POST', `/api/v1/downloads/${taskId}/cancel`);
    return this.downloadTaskOutcome(result);
  }

  async reportDownloadFailure(taskId: string, errorCode: string,
                              errorMessage: string): Promise<DownloadTaskOutcome> {
    if (!UUID_PATTERN.test(taskId)) {
      return this.downloadTaskFail({ kind: 'VALIDATION_FAILED', message: 'taskId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('POST', `/api/v1/downloads/${taskId}/failure`, {
      errorCode: errorCode.trim().slice(0, 64) || 'LOCAL_SAVE_FAILED',
      errorMessage: errorMessage.trim().slice(0, 255) || '本地保存或校验失败'
    });
    return this.downloadTaskOutcome(result);
  }

  private downloadTaskOutcome(result: JsonRequestResult): DownloadTaskOutcome {
    if (!result.ok) {
      return this.downloadTaskFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    const task = parseDownloadTask(result.body);
    if (!task) {
      return this.downloadTaskFail({ kind: 'INVALID_RESPONSE', message: '下载任务响应格式非法' },
        result.statusCode, result.durationMs);
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      task, error: null, unauthorized: false
    };
  }

  private downloadTaskFail(error: RecognitionError, statusCode: number | null,
                           durationMs: number, unauthorized = false): DownloadTaskOutcome {
    return { ok: false, statusCode, durationMs, task: null, error, unauthorized };
  }

  async generateLyricsDraft(input: LyricsDraftGenerateInput): Promise<LyricsDraftOutcome> {
    const result = await this.requestJson('POST', '/api/v1/lyrics-drafts', {
      recordingId: input.recordingId ?? null,
      theme: input.theme,
      targetLanguage: input.targetLanguage,
      mood: input.mood ?? null,
      style: input.style ?? null,
      structure: input.structure ?? null
    });
    return this.lyricsDraftOutcome(result);
  }

  async listLyricsDrafts(page: number, size: number,
                         recordingId?: string | null): Promise<LyricsDraftListOutcome> {
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 50) {
      return {
        ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: '分页参数非法' }, null, 0),
        page: null
      };
    }
    const recordingQuery = recordingId ? `&recordingId=${encodeURIComponent(recordingId)}` : '';
    const result = await this.requestJson('GET',
      `/api/v1/lyrics-drafts?page=${page}&size=${size}${recordingQuery}`);
    if (!result.ok) {
      return {
        ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
          result.statusCode, result.durationMs, result.unauthorized),
        page: null
      };
    }
    const rawItems = Array.isArray(result.body?.items) ? result.body.items : null;
    if (!rawItems) {
      return {
        ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词草稿响应缺少 items 数组' },
          result.statusCode, result.durationMs),
        page: null
      };
    }
    const items: LyricsDraftView[] = [];
    for (const raw of rawItems) {
      const draft = parseLyricsDraft(raw);
      if (!draft) {
        return {
          ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词草稿条目字段不完整' },
            result.statusCode, result.durationMs),
          page: null
        };
      }
      items.push(draft);
    }
    const pageView: LyricsDraftPage = {
      items,
      page: num(result.body?.page, page),
      size: num(result.body?.size, size),
      totalElements: num(result.body?.totalElements, items.length),
      totalPages: num(result.body?.totalPages, items.length > 0 ? 1 : 0)
    };
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      page: pageView, error: null, unauthorized: false
    };
  }

  async getLyricsDraft(draftId: string): Promise<LyricsDraftOutcome> {
    if (!UUID_PATTERN.test(draftId)) {
      return {
        ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'draftId 不是合法 UUID' }, null, 0),
        draft: null
      };
    }
    const result = await this.requestJson('GET', `/api/v1/lyrics-drafts/${draftId}`);
    return this.lyricsDraftOutcome(result);
  }

  async updateLyricsDraft(draftId: string, content: string): Promise<LyricsDraftOutcome> {
    if (!UUID_PATTERN.test(draftId)) {
      return {
        ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'draftId 不是合法 UUID' }, null, 0),
        draft: null
      };
    }
    const result = await this.requestJson('PATCH', `/api/v1/lyrics-drafts/${draftId}`, { content });
    return this.lyricsDraftOutcome(result);
  }

  async deleteLyricsDraft(draftId: string): Promise<SimpleOutcome> {
    if (!UUID_PATTERN.test(draftId)) {
      return this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'draftId 不是合法 UUID' }, null, 0);
    }
    const result = await this.requestJson('DELETE', `/api/v1/lyrics-drafts/${draftId}`);
    if (!result.ok) {
      return this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized);
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      error: null, unauthorized: false
    };
  }

  private lyricsDraftOutcome(result: JsonRequestResult): LyricsDraftOutcome {
    if (!result.ok) {
      return {
        ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
          result.statusCode, result.durationMs, result.unauthorized),
        draft: null
      };
    }
    const draft = parseLyricsDraft(result.body);
    if (!draft) {
      return {
        ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词草稿响应格式非法' },
          result.statusCode, result.durationMs),
        draft: null
      };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      draft, error: null, unauthorized: false
    };
  }


  async listWebContexts(page: number, size: number, recordingId?: string | null): Promise<WebContextListOutcome> {
    if (!Number.isInteger(page) || page < 0) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'page 必须是非负整数' }, null, 0), page: null };
    }
    if (!Number.isInteger(size) || size < 1 || size > 100) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'size 必须是 1–100 的整数' }, null, 0), page: null };
    }
    let query = `?page=${page}&size=${size}`;
    if (recordingId) {
      if (!UUID_PATTERN.test(recordingId)) {
        return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' }, null, 0), page: null };
      }
      query += `&recordingId=${encodeURIComponent(recordingId)}`;
    }
    const result = await this.requestJson('GET', `/api/v1/web-contexts${query}`);
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), page: null };
    }
    const parsed = parseWebContextPage(result.body);
    if (!parsed) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '网页上下文响应格式非法' },
        result.statusCode, result.durationMs), page: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      page: parsed, error: null, unauthorized: false };
  }

  async getWebContext(contextId: string): Promise<WebContextOutcome> {
    if (!UUID_PATTERN.test(contextId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'contextId 不是合法 UUID' }, null, 0), context: null };
    }
    const result = await this.requestJson('GET', `/api/v1/web-contexts/${contextId}`);
    return this.webContextOutcome(result);
  }

  async linkWebContext(contextId: string, recordingId: string): Promise<WebContextOutcome> {
    if (!UUID_PATTERN.test(contextId) || !UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'contextId/recordingId 必须是合法 UUID' }, null, 0), context: null };
    }
    const result = await this.requestJson('POST', `/api/v1/web-contexts/${contextId}/link`, { recordingId });
    return this.webContextOutcome(result);
  }

  async unlinkWebContext(contextId: string): Promise<WebContextOutcome> {
    if (!UUID_PATTERN.test(contextId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'contextId 不是合法 UUID' }, null, 0), context: null };
    }
    const result = await this.requestJson('DELETE', `/api/v1/web-contexts/${contextId}/link`);
    return this.webContextOutcome(result);
  }

  private webContextOutcome(result: JsonRequestResult): WebContextOutcome {
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), context: null };
    }
    const context = parseWebContext(result.body);
    if (!context) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '网页上下文响应格式非法' },
        result.statusCode, result.durationMs), context: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      context, error: null, unauthorized: false };
  }

  async getExtensionPairing(): Promise<ExtensionPairingOutcome> {
    const result = await this.requestJson('GET', '/api/v1/extension-pairing');
    return this.pairingOutcome(result);
  }

  async regenerateExtensionPairing(): Promise<ExtensionPairingOutcome> {
    const result = await this.requestJson('POST', '/api/v1/extension-pairing/regenerate', {});
    return this.pairingOutcome(result);
  }

  private pairingOutcome(result: JsonRequestResult): ExtensionPairingOutcome {
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), pairing: null };
    }
    const pairing = parsePairing(result.body);
    if (!pairing) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '扩展配对响应格式非法' },
        result.statusCode, result.durationMs), pairing: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      pairing, error: null, unauthorized: false };
  }

  async getServiceStatus(): Promise<ServiceStatusOutcome> {
    const result = await this.requestJson('GET', '/api/v1/settings/service-status');
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), status: null };
    }
    const status = parseServiceStatus(result.body);
    if (!status) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '服务状态响应格式非法' },
        result.statusCode, result.durationMs), status: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      status, error: null, unauthorized: false };
  }

  async getSettings(): Promise<SettingsOutcome> {
    const result = await this.requestJson('GET', '/api/v1/settings');
    return this.settingsOutcome(result);
  }

  async updateSettings(lyrics: LyricsPreference,
                       providers: ProviderConfigUpdate[],
                       translation?: TranslationSettingsUpdate,
                       aiLyrics?: AiLyricsSettingsUpdate,
                       recognition?: RecognitionSettingsUpdate): Promise<SettingsOutcome> {
    const payload: Record<string, unknown> = { lyrics, providers };
    if (translation) {
      payload.translation = translation;
    }
    if (aiLyrics) {
      payload.aiLyrics = aiLyrics;
    }
    if (recognition) {
      payload.recognition = recognition;
    }
    const result = await this.requestJson('PUT', '/api/v1/settings', payload);
    return this.settingsOutcome(result);
  }

  async getLyrics(recordingId: string, language?: string | null,
                  preferSynced?: boolean | null): Promise<LyricsOutcome> {
    if (!UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null, 0), lyrics: null };
    }
    const params: string[] = [];
    if (language && language.trim()) {
      params.push(`language=${encodeURIComponent(language.trim())}`);
    }
    if (preferSynced !== undefined && preferSynced !== null) {
      params.push(`preferSynced=${preferSynced ? 'true' : 'false'}`);
    }
    const query = params.length > 0 ? `?${params.join('&')}` : '';
    const result = await this.requestJson('GET', `/api/v1/recordings/${recordingId}/lyrics${query}`);
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), lyrics: null };
    }
    const lyrics = parseLyrics(result.body);
    if (!lyrics) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词响应格式非法' },
        result.statusCode, result.durationMs), lyrics: null };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      lyrics, error: null, unauthorized: false
    };
  }

  async getLyricsVariants(recordingId: string, targetLanguage?: string | null): Promise<LyricsVariantsOutcome> {
    if (!UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null, 0), variants: null };
    }
    const query = targetLanguage && targetLanguage.trim()
      ? `?targetLanguage=${encodeURIComponent(targetLanguage.trim())}` : '';
    const result = await this.requestJson('GET',
      `/api/v1/recordings/${recordingId}/lyrics/variants${query}`);
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), variants: null };
    }
    const translation = result.body?.translation == null
      ? null : parseLyricsVariant(result.body.translation);
    const transliteration = result.body?.transliteration == null
      ? null : parseLyricsVariant(result.body.transliteration);
    if ((result.body?.translation != null && !translation)
        || (result.body?.transliteration != null && !transliteration)) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词变体响应格式非法' },
        result.statusCode, result.durationMs), variants: null };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      variants: { translation, transliteration }, error: null, unauthorized: false
    };
  }

  async translateLyrics(recordingId: string, targetLanguage?: string | null): Promise<LyricsVariantOutcome> {
    if (!UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null, 0), variant: null };
    }
    const result = await this.requestJson('POST',
      `/api/v1/recordings/${recordingId}/lyrics/translate`,
      targetLanguage ? { targetLanguage } : {});
    return this.variantOutcome(result);
  }

  async transliterateLyrics(recordingId: string): Promise<LyricsVariantOutcome> {
    if (!UUID_PATTERN.test(recordingId)) {
      return { ...this.simpleFail({ kind: 'VALIDATION_FAILED', message: 'recordingId 不是合法 UUID' },
        null, 0), variant: null };
    }
    const result = await this.requestJson('POST',
      `/api/v1/recordings/${recordingId}/lyrics/transliterate`, {});
    return this.variantOutcome(result);
  }

  private variantOutcome(result: JsonRequestResult): LyricsVariantOutcome {
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), variant: null };
    }
    const variant = parseLyricsVariant(result.body);
    if (!variant) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌词变体响应格式非法' },
        result.statusCode, result.durationMs), variant: null };
    }
    return {
      ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      variant, error: null, unauthorized: false
    };
  }

  private playlistSummaryOutcome(result: JsonRequestResult): PlaylistSummaryOutcome {
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), playlist: null };
    }
    const playlist = parsePlaylistSummary(result.body);
    if (!playlist) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '歌单响应缺少 playlistId' },
        result.statusCode, result.durationMs), playlist: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      playlist, error: null, unauthorized: false };
  }

  private settingsOutcome(result: JsonRequestResult): SettingsOutcome {
    if (!result.ok) {
      return { ...this.simpleFail(result.error ?? { kind: 'UNKNOWN', message: '请求失败' },
        result.statusCode, result.durationMs, result.unauthorized), settings: null };
    }
    const settings = parseSettings(result.body);
    if (!settings) {
      return { ...this.simpleFail({ kind: 'INVALID_RESPONSE', message: '设置响应格式非法' },
        result.statusCode, result.durationMs), settings: null };
    }
    return { ok: true, statusCode: result.statusCode, durationMs: result.durationMs,
      settings, error: null, unauthorized: false };
  }

  private async requestJson(method: string, path: string, payload?: unknown): Promise<JsonRequestResult> {
    const startedAt = Date.now();
    const sent = await this.send(method, path, payload);
    if (sent.kind === 'no-token') {
      return { ok: false, statusCode: 401, durationMs: Date.now() - startedAt, body: null,
        error: { kind: 'UNAUTHENTICATED', message: '请先登录' }, unauthorized: true };
    }
    if (sent.kind === 'network') {
      this.log(`${method} ${path} 网络失败：${sent.error.kind} ${sent.error.message}`);
      return { ok: false, statusCode: null, durationMs: sent.durationMs, body: null,
        error: sent.error, unauthorized: false };
    }
    if (sent.statusCode === 401) {
      return { ok: false, statusCode: 401, durationMs: sent.durationMs, body: null,
        error: { kind: 'UNAUTHENTICATED', message: '登录已失效，请重新登录' }, unauthorized: true };
    }
    const body = asRecord(parseJson(sent.text));
    if (sent.statusCode < 200 || sent.statusCode >= 300) {
      const error = describeHttpError(sent.statusCode, body, sent.retryAfterSeconds);
      this.log(`${method} ${path} 失败 HTTP ${sent.statusCode} code=${error.kind}`);
      return { ok: false, statusCode: sent.statusCode, durationMs: sent.durationMs, body,
        error, unauthorized: false };
    }
    return { ok: true, statusCode: sent.statusCode, durationMs: sent.durationMs, body,
      error: null, unauthorized: false };
  }

  private simpleFail(error: RecognitionError, statusCode: number | null,
                     durationMs: number, unauthorized = false): SimpleOutcome {
    return { ok: false, statusCode, durationMs, error, unauthorized };
  }

  private favoriteFail(error: RecognitionError, statusCode: number | null,
                       durationMs: number, unauthorized = false): FavoriteOutcome {
    return { ok: false, statusCode, durationMs, recordingId: null, favorite: null,
      error, unauthorized };
  }

  private historyFail(error: RecognitionError, statusCode: number | null,
                      durationMs: number, unauthorized = false): RecognitionHistoryOutcome {
    return { ok: false, statusCode, durationMs, page: null, error, unauthorized };
  }

  private async send(method: string, path: string, payload?: unknown): Promise<SendResult> {
    const token = this.auth.getAccessToken();
    if (!token) {
      return { kind: 'no-token' };
    }
    const config = this.store.get();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), config.requestTimeoutMs);
    const startedAt = Date.now();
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
      const retryAfter = response.headers.get('Retry-After');
      const parsedRetry = retryAfter === null ? NaN : Number(retryAfter);
      if (response.status === 401) {
        this.auth.invalidateSession('登录已失效，请重新登录');
      }
      return {
        kind: 'response',
        statusCode: response.status,
        text,
        retryAfterSeconds: Number.isFinite(parsedRetry) ? parsedRetry : null,
        durationMs: Date.now() - startedAt
      };
    } catch (error) {
      return { kind: 'network', error: classifyNetworkError(error), durationMs: Date.now() - startedAt };
    } finally {
      clearTimeout(timer);
    }
  }

  private submitFail(
    error: RecognitionError,
    statusCode: number | null,
    durationMs: number,
    unauthorized = false
  ): RecognitionSubmitOutcome {
    return { ok: false, statusCode, durationMs, submit: null, error, unauthorized };
  }

  private confirmFail(
    error: RecognitionError,
    statusCode: number | null,
    durationMs: number,
    unauthorized = false
  ): RecognitionConfirmOutcome {
    return { ok: false, statusCode, durationMs, result: null, error, unauthorized };
  }

  private libraryFail(
    error: RecognitionError,
    statusCode: number | null,
    durationMs: number,
    unauthorized = false
  ): LibraryOutcome {
    return { ok: false, statusCode, durationMs, page: null, error, unauthorized };
  }

  private libraryDetailFail(
    error: RecognitionError,
    statusCode: number | null,
    durationMs: number,
    unauthorized = false
  ): LibraryDetailOutcome {
    return { ok: false, statusCode, durationMs, item: null, error, unauthorized };
  }
}
