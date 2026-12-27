export interface BackendLaunchConfig {
  cwd: string;
  command: string;
  args: string[];
  envFile: string;
  startupTimeoutMs: number;
}

export interface AppConfig {
  apiBaseUrl: string;
  healthPath: string;
  readyPath: string;
  requestTimeoutMs: number;
  healthRefreshMs: number;
  backend: BackendLaunchConfig;
}

export interface ProbeFailure {
  kind: string;
  message: string;
}

export interface ProbeResult {
  ok: boolean;
  path: string;
  url: string;
  statusCode: number | null;
  durationMs: number;
  checkedAt: string;
  detail: string | null;
  failure: ProbeFailure | null;
}

export type RuntimeState = 'STARTING' | 'UP' | 'NOT_READY' | 'DOWN' | 'STOPPING';

export interface RuntimeStatus {
  state: RuntimeState;
  managedByApp: boolean;
  pid: number | null;
  checkedAt: string | null;
  health: ProbeResult | null;
  ready: ProbeResult | null;
  message: string;
}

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

export interface UserErrorView {
  code: string;
  message: string;
  retryable: boolean;
  details: Record<string, unknown>;
  source: string | null;
  timestamp: string | null;
}

export interface AuthError {
  kind: string;
  message: string;
  retryable?: boolean;
  details?: Record<string, unknown>;
  source?: string | null;
  timestamp?: string | null;
}

export interface AuthOutcome {
  status: AuthPublicStatus;
  error: AuthError | null;
}

export interface ApiResult {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  data: unknown;
  error: AuthError | null;
  unauthorized: boolean;
}

export type ClipFormat = 'MP3' | 'M4A' | 'WAV' | 'FLAC' | 'OGG';

export interface ClipSelection {
  fileName: string;
  format: ClipFormat | null;
  extension: string;
  sizeBytes: number;
  durationMs: number | null;
  accepted: boolean;
  reasons: string[];
  notes: string[];
}

export interface ConsentRecord {
  id: string;
  scope: string;
  purpose: string;
  grantedAt: string | null;
  expiresAt: string | null;
  retentionDays: number;
  active: boolean;
}

export interface ConsentOutcome {
  ok: boolean;
  statusCode: number | null;
  consent: ConsentRecord | null;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface ClipRecord {
  clipId: string;
  consentId: string;
  format: string;
  contentType: string;
  sizeBytes: number;
  durationMs: number;
  fileName: string;
  createdAt: string;
  expiresAt: string;
  retentionDays: number;
  status: string;
}

export interface ClipUploadOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  clip: ClipRecord | null;
  error: AuthError | null;
  unauthorized: boolean;
  endpointMissing: boolean;
}

export type RecognitionStatus = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'NO_MATCH' | 'FAILED' | 'CANCELLED';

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

export interface RecognitionSubmitOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  submit: RecognitionSubmitResult | null;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface RecognitionQueryOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  task: RecognitionTask | null;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface RecognitionConfirmResult {
  recognitionId: string;
  candidateId: string;
  recordingId: string;
  addedToLibrary: boolean;
  confirmedAt: string | null;
}

export interface RecognitionConfirmOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  result: RecognitionConfirmResult | null;
  error: AuthError | null;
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
  error: AuthError | null;
  unauthorized: boolean;
}

export interface LibraryDetailOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  item: LibraryItem | null;
  error: AuthError | null;
  unauthorized: boolean;
}

/* ---------------- M3 收藏 / 历史 / 歌单 / 设置 ---------------- */

export interface SimpleOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface FavoriteOutcome extends SimpleOutcome {
  recordingId: string | null;
  favorite: boolean | null;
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

export interface RecognitionSettingsUpdate {
  apiKey?: string;
  acrCloud?: AcrCloudSettingsUpdate;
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

export interface SettingsView {
  lyrics: LyricsPreference;
  translation: TranslationSettingsView;
  aiLyrics: AiLyricsSettingsView;
  recognition: RecognitionSettingsView;
  acrCloud: AcrCloudSettingsView;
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

/* ---------------- M4 歌词 ---------------- */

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

/** DONE 只表示片段已上传并提交识曲，识别结论以 SUCCEEDED / NO_MATCH / FAILED（或 TIMEOUT）为准 */
export type CaptureState =
  | 'IDLE'
  | 'REQUESTING'
  | 'CAPTURING'
  | 'UPLOADING'
  | 'DONE'
  | 'RECOGNIZING'
  | 'SUCCEEDED'
  | 'NO_MATCH'
  | 'FAILED'
  | 'TIMEOUT'
  | 'ERROR';

export interface CaptureClipInfo {
  clipId: string;
  durationMs: number;
  sizeBytes: number;
  format: string;
  fileName: string;
  localDurationMs: number | null;
}

export interface CaptureRecognitionInfo {
  recognitionId: string;
  status: string;
  providerId: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  /** 结果来自 Mock Provider：只作为链路验证，不代表真实识别成功 */
  mockProvider: boolean;
  candidates: Array<{
    title: string;
    artists: string[];
    album: string | null;
    confidence: number | null;
    mock: boolean;
  }>;
}

export interface CaptureStatus {
  state: CaptureState;
  consentGranted: boolean;
  message: string;
  error: { kind: string; message: string } | null;
  startedAt: string | null;
  elapsedMs: number;
  level: number;
  peakLevel: number;
  clip: CaptureClipInfo | null;
  recognition: CaptureRecognitionInfo | null;
  tempFilesRemaining: number;
  updatedAt: string;
}

export interface CaptureConsentState {
  granted: boolean;
  grantedAt: string | null;
  updatedAt: string | null;
}

export type RecognizerStatus = 'READY' | 'NO_KEY' | 'UNKNOWN';

export interface RecognizerProviderView {
  providerId: string;
  capability: string;
  enabled: boolean;
  configReady: boolean;
  missingConfigItems: string[];
  runtimeDisabled: boolean;
  runtimeDisableReason: string | null;
}

export interface RecognizerAvailability {
  status: RecognizerStatus;
  message: string;
  realProviderReady: boolean;
  realProviderIds: string[];
  mockOnly: boolean;
  checkedAt: string | null;
  providers: RecognizerProviderView[];
}

export interface AppInfo {
  captureShortcut: string;
  captureShortcutRegistered: boolean;
  panelVisible: boolean;
}

/* ---------------- M2 补全与试听（主进程投影后的视图模型） ---------------- */

export interface EnrichMetadataView {
  title: string | null;
  artists: string[];
  album: string | null;
  releaseDate: string | null;
  durationMs: number | null;
  isrc: string | null;
  recordingMbid: string | null;
  releaseMbid: string | null;
  /** 主进程在送去渲染前会清空该字段：第三方地址只留在主进程，渲染进程恒为 null */
  storePageUrl: string | null;
}

export interface EnrichCoverView {
  available: boolean;
  size: number | null;
  source: string | null;
  reason: string | null;
  error?: UserErrorView | null;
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
  /** MATCHED/PARTIAL 才代表上游资料命中；UNMATCHED 只是「源可用但没匹配上」 */
  verified: boolean;
  metadata: EnrichMetadataView;
  cover: EnrichCoverView;
  provenance: Record<string, string>;
  conflicts: EnrichConflictView[];
  generatedAt: string | null;
  error?: UserErrorView | null;
  warnings?: UserErrorView[];
}

export interface PreviewView {
  available: boolean;
  source: string | null;
  region: string | null;
  durationSeconds: number | null;
  mimeType: string | null;
  expiresAt: string | null;
  expiresAtMs: number | null;
  downloadAllowed: boolean;
  reason: string | null;
  retryAfterSeconds: number | null;
  error?: UserErrorView | null;
}

export interface PreviewErrorView {
  code: string;
  message: string;
  retryable: boolean;
}

export interface EnrichOutcomeView {
  ok: boolean;
  statusCode: number | null;
  view: EnrichView | null;
  error: PreviewErrorView | null;
}

export interface PreviewOutcomeView {
  ok: boolean;
  statusCode: number | null;
  view: PreviewView | null;
  error: PreviewErrorView | null;
}

export interface CoverOutcomeView {
  ok: boolean;
  statusCode: number | null;
  dataUrl: string | null;
  contentType: string | null;
  source: string | null;
  error: PreviewErrorView | null;
}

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

export interface PreviewStreamUrlOutcome {
  ok: boolean;
  url: string | null;
  error: PreviewErrorView | null;
}

export interface PreviewReleasedEvent {
  reason: string;
  releasedAt: string;
}

/* ---------------- M6 音乐获取与本地文件 ---------------- */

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
  error: AuthError | null;
  unauthorized: boolean;
}

export interface DownloadTaskView {
  taskId: string;
  recordingId: string;
  providerId: string;
  sourceId: string;
  fileName: string;
  format: string;
  mimeType: string | null;
  expectedSizeBytes: number | null;
  bytesDownloaded: number;
  totalBytes: number | null;
  license: string | null;
  licenseUrl: string | null;
  pageUrl: string | null;
  status: string;
  errorCode: string | null;
  errorMessage: string | null;
  deduplicated: boolean;
  createdAt: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  error?: UserErrorView | null;
}

export interface DownloadTaskOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  task: DownloadTaskView | null;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface DownloadStartOutcome {
  ok: boolean;
  task: DownloadTaskView | null;
  started: boolean;
  error: string | null;
  unauthorized: boolean;
}

export interface DownloadCancelOutcome {
  ok: boolean;
  task: DownloadTaskView | null;
  error: string | null;
  unauthorized: boolean;
}

export interface DownloadListOutcome {
  ok: boolean;
  statusCode: number | null;
  durationMs: number;
  items: DownloadTaskView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  error: AuthError | null;
  unauthorized: boolean;
}

export interface LocalFileView {
  id: string;
  recordingId: string;
  title: string;
  artists: string[];
  fileName: string;
  filePath: string;
  format: string;
  sizeBytes: number;
  durationMs: number | null;
  sourceProvider: string;
  license: string | null;
  licenseUrl: string | null;
  pageUrl: string | null;
  taskId: string | null;
  addedAt: string;
  managed: boolean;
  exists: boolean;
  sizeMatches: boolean;
  status: 'OK' | 'MISSING' | 'MODIFIED';
}

export interface LocalMusicSettings {
  downloadDirectory: string;
  defaultDirectory: string;
  configured: boolean;
}

export interface LocalMusicSettingsOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
  settings: LocalMusicSettings | null;
  canceled: boolean;
}

export interface LocalFileOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
  file: LocalFileView | null;
}

export interface LocalImportOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
  file: LocalFileView | null;
  recordingId: string | null;
  created: boolean;
}

export interface LocalFileListOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
  files: LocalFileView[];
}

export interface LocalFileRemoveOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
  deletedFile: boolean;
}

export interface DownloadUpdateEvent {
  task: DownloadTaskView;
  phase: 'READY' | 'RUNNING' | 'SAVED' | 'FAILED' | 'CANCELLED';
  localFile: LocalFileView | null;
  error: string | null;
}

/* ---------------- M7 AI 原创歌词草稿 ---------------- */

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

export interface WebContextOpenResult {
  ok: boolean;
  error: string | null;
}

export interface MusicBridgeApi {
  getConfig: () => Promise<AppConfig>;
  updateApiBaseUrl: (value: string) => Promise<AppConfig>;
  getStatus: () => Promise<RuntimeStatus>;
  refreshStatus: () => Promise<RuntimeStatus>;
  startBackend: () => Promise<RuntimeStatus>;
  stopBackend: () => Promise<RuntimeStatus>;
  captureScreenshot: () => Promise<string | null>;
  getEvidenceDir: () => Promise<string>;
  selectClipFile: () => Promise<ClipSelection | null>;
  getClipSelection: () => Promise<ClipSelection | null>;
  createConsent: (retentionDays: number) => Promise<ConsentOutcome>;
  uploadClip: (consentId: string) => Promise<ClipUploadOutcome>;
  submitRecognition: (clipId: string, consentId: string) => Promise<RecognitionSubmitOutcome>;
  getRecognition: (recognitionId: string) => Promise<RecognitionQueryOutcome>;
  confirmCandidate: (
    recognitionId: string,
    candidateId: string,
    addToLibrary: boolean
  ) => Promise<RecognitionConfirmOutcome>;
  listLibrary: (page: number, size: number) => Promise<LibraryOutcome>;
  getLibraryRecording: (recordingId: string) => Promise<LibraryDetailOutcome>;
  setFavorite: (recordingId: string, favorite: boolean) => Promise<FavoriteOutcome>;
  removeFromLibrary: (recordingId: string) => Promise<SimpleOutcome>;
  listFavorites: (page: number, size: number) => Promise<LibraryOutcome>;
  listRecognitionHistory: (
    page: number,
    size: number,
    status?: string | null
  ) => Promise<RecognitionHistoryOutcome>;
  listPlaylists: () => Promise<PlaylistListOutcome>;
  createPlaylist: (title: string) => Promise<PlaylistSummaryOutcome>;
  renamePlaylist: (playlistId: string, title: string) => Promise<PlaylistSummaryOutcome>;
  deletePlaylist: (playlistId: string) => Promise<SimpleOutcome>;
  listPlaylistItems: (
    playlistId: string,
    page: number,
    size: number
  ) => Promise<PlaylistItemsOutcome>;
  addPlaylistItem: (playlistId: string, recordingId: string) => Promise<PlaylistAddOutcome>;
  removePlaylistItem: (playlistId: string, recordingId: string) => Promise<SimpleOutcome>;
  listRecordingSources: (recordingId: string) => Promise<RecordingSourcesOutcome>;
  openSourcePage: (url: string) => Promise<{ ok: boolean; error: string | null }>;
  startDownload: (recordingId: string, sourceId: string, title: string, artists: string[]) =>
    Promise<DownloadStartOutcome>;
  cancelDownload: (taskId: string) => Promise<DownloadCancelOutcome>;
  listDownloads: (page: number, size: number) => Promise<DownloadListOutcome>;
  getDownload: (taskId: string) => Promise<DownloadTaskOutcome>;
  getLocalMusicSettings: () => Promise<LocalMusicSettings>;
  chooseLocalMusicDirectory: () => Promise<LocalMusicSettingsOutcome>;
  updateLocalMusicSettings: (directory: string) => Promise<LocalMusicSettingsOutcome>;
  listLocalFiles: (recordingId?: string | null) => Promise<LocalFileListOutcome>;
  importLocalFile: (recordingId: string, title: string, artists: string[]) => Promise<LocalFileOutcome>;
  importLocalRecording: () => Promise<LocalImportOutcome>;
  openLocalFileFolder: (fileId: string) => Promise<{
    ok: boolean; error: string | null; errorCode?: string | null; retryable?: boolean;
  }>;
  removeLocalFile: (fileId: string, deleteFile: boolean) => Promise<LocalFileRemoveOutcome>;
  onDownloadUpdate: (callback: (event: DownloadUpdateEvent) => void) => () => void;
  getSettings: () => Promise<SettingsOutcome>;
  updateSettings: (
    lyrics: LyricsPreference,
    providers: ProviderConfigUpdate[],
    translation?: TranslationSettingsUpdate,
    aiLyrics?: AiLyricsSettingsUpdate,
    recognition?: RecognitionSettingsUpdate
  ) => Promise<SettingsOutcome>;
  getLyrics: (
    recordingId: string,
    language?: string | null,
    preferSynced?: boolean | null
  ) => Promise<LyricsOutcome>;
  getLyricsVariants: (
    recordingId: string,
    targetLanguage?: string | null
  ) => Promise<LyricsVariantsOutcome>;
  translateLyrics: (
    recordingId: string,
    targetLanguage?: string | null
  ) => Promise<LyricsVariantOutcome>;
  transliterateLyrics: (recordingId: string) => Promise<LyricsVariantOutcome>;
  generateLyricsDraft: (input: LyricsDraftGenerateInput) => Promise<LyricsDraftOutcome>;
  listLyricsDrafts: (page: number, size: number, recordingId?: string | null) =>
    Promise<LyricsDraftListOutcome>;
  getLyricsDraft: (draftId: string) => Promise<LyricsDraftOutcome>;
  updateLyricsDraft: (draftId: string, content: string) => Promise<LyricsDraftOutcome>;
  deleteLyricsDraft: (draftId: string) => Promise<SimpleOutcome>;
  listWebContexts: (page: number, size: number, recordingId?: string | null) => Promise<WebContextListOutcome>;
  getWebContext: (contextId: string) => Promise<WebContextOutcome>;
  linkWebContext: (contextId: string, recordingId: string) => Promise<WebContextOutcome>;
  unlinkWebContext: (contextId: string) => Promise<WebContextOutcome>;
  openWebContext: (contextId: string) => Promise<WebContextOpenResult>;
  getExtensionPairing: () => Promise<ExtensionPairingOutcome>;
  regenerateExtensionPairing: () => Promise<ExtensionPairingOutcome>;
  getServiceStatus: () => Promise<ServiceStatusOutcome>;
  getCaptureStatus: () => Promise<CaptureStatus>;
  getCaptureConsent: () => Promise<CaptureConsentState>;
  grantCaptureConsent: () => Promise<CaptureConsentState>;
  revokeCaptureConsent: () => Promise<CaptureConsentState>;
  startCapture: () => Promise<CaptureStatus>;
  stopCapture: () => Promise<CaptureStatus>;
  refreshCaptureTask: () => Promise<CaptureStatus>;
  getRecognizerAvailability: () => Promise<RecognizerAvailability>;
  enrichCandidate: (recognitionId: string, candidateId: string) => Promise<EnrichOutcomeView>;
  describePreview: (
    recognitionId: string,
    candidateId: string,
    force?: boolean
  ) => Promise<PreviewOutcomeView>;
  getPreviewStreamUrl: (candidateId: string) => Promise<PreviewStreamUrlOutcome>;
  stopPreview: (candidateId?: string) => Promise<{ ok: boolean }>;
  getPreviewCover: (
    recognitionId: string,
    candidateId: string,
    size?: number
  ) => Promise<CoverOutcomeView>;
  openStorePage: (candidateId: string) => Promise<{ ok: boolean; error: string | null }>;
  onPreviewReleased: (callback: (event: PreviewReleasedEvent) => void) => () => void;
  resolvePlayback: (recordingId: string) => Promise<PlaybackResolveOutcome>;
  stopPlayback: (recordingId?: string) => Promise<{ ok: boolean }>;
  onPlaybackStopRequested: (callback: (payload: { reason: string }) => void) => () => void;
  getAppInfo: () => Promise<AppInfo>;
  showPanel: () => Promise<void>;
  hidePanel: () => Promise<void>;
  quitApp: () => Promise<void>;
  openWorkbench: (page?: string, recognitionId?: string | null) => Promise<boolean>;
  onNavigate: (callback: (payload: { page: string; recognitionId: string | null }) => void) => () => void;
  onStatus: (callback: (status: RuntimeStatus) => void) => () => void;
  onCaptureStatus: (callback: (status: CaptureStatus) => void) => () => void;
  versions: {
    electron: string;
    node: string;
    chrome: string;
  };
}

/* ---------------- M8 浏览器扩展网页上下文与配置状态 ---------------- */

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
  extensionEndpoint: {
    available: boolean;
    statusPath: string;
  };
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
