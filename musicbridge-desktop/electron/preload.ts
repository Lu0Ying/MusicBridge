import { contextBridge, ipcRenderer } from 'electron';

const api = {
  getConfig: () => ipcRenderer.invoke('config:get'),
  updateApiBaseUrl: (value: string) => ipcRenderer.invoke('config:update-api-base-url', value),
  getStatus: () => ipcRenderer.invoke('status:get'),
  refreshStatus: () => ipcRenderer.invoke('status:refresh'),
  startBackend: () => ipcRenderer.invoke('backend:start'),
  stopBackend: () => ipcRenderer.invoke('backend:stop'),
  captureScreenshot: () => ipcRenderer.invoke('evidence:capture'),
  getEvidenceDir: () => ipcRenderer.invoke('evidence:get-dir'),
  // 文件导入：路径与令牌都留在主进程，渲染进程只拿到展示信息与结果
  selectClipFile: () => ipcRenderer.invoke('clip:select'),
  getClipSelection: () => ipcRenderer.invoke('clip:selection'),
  createConsent: (retentionDays: number) => ipcRenderer.invoke('consent:create', retentionDays),
  uploadClip: (consentId: string) => ipcRenderer.invoke('clip:upload', consentId),
  // 识曲与曲库：渲染进程只传参数、只收投影结果，令牌与轮询请求均在主进程完成
  submitRecognition: (clipId: string, consentId: string) =>
    ipcRenderer.invoke('recognition:submit', clipId, consentId),
  getRecognition: (recognitionId: string) => ipcRenderer.invoke('recognition:get', recognitionId),
  confirmCandidate: (recognitionId: string, candidateId: string, addToLibrary: boolean) =>
    ipcRenderer.invoke('recognition:confirm', recognitionId, candidateId, addToLibrary),
  listLibrary: (page: number, size: number) => ipcRenderer.invoke('library:list', page, size),
  getLibraryRecording: (recordingId: string) => ipcRenderer.invoke('library:get', recordingId),
  setFavorite: (recordingId: string, favorite: boolean) =>
    ipcRenderer.invoke('library:favorite', recordingId, favorite),
  removeFromLibrary: (recordingId: string) =>
    ipcRenderer.invoke('library:remove', recordingId),
  listFavorites: (page: number, size: number) =>
    ipcRenderer.invoke('library:list-favorites', page, size),
  // 识别历史、歌单与设置：同样只在主进程附加令牌与发起请求
  listRecognitionHistory: (page: number, size: number, status?: string | null) =>
    ipcRenderer.invoke('recognition-history:list', page, size, status ?? null),
  listPlaylists: () => ipcRenderer.invoke('playlist:list'),
  createPlaylist: (title: string) => ipcRenderer.invoke('playlist:create', title),
  renamePlaylist: (playlistId: string, title: string) =>
    ipcRenderer.invoke('playlist:rename', playlistId, title),
  deletePlaylist: (playlistId: string) => ipcRenderer.invoke('playlist:delete', playlistId),
  listPlaylistItems: (playlistId: string, page: number, size: number) =>
    ipcRenderer.invoke('playlist:items', playlistId, page, size),
  addPlaylistItem: (playlistId: string, recordingId: string) =>
    ipcRenderer.invoke('playlist:item-add', playlistId, recordingId),
  removePlaylistItem: (playlistId: string, recordingId: string) =>
    ipcRenderer.invoke('playlist:item-remove', playlistId, recordingId),
  getLyrics: (recordingId: string, language?: string | null, preferSynced?: boolean | null) =>
    ipcRenderer.invoke('lyrics:get', recordingId, language ?? null, preferSynced ?? null),
  getLyricsVariants: (recordingId: string, targetLanguage?: string | null) =>
    ipcRenderer.invoke('lyrics:variants', recordingId, targetLanguage ?? null),
  translateLyrics: (recordingId: string, targetLanguage?: string | null) =>
    ipcRenderer.invoke('lyrics:translate', recordingId, targetLanguage ?? null),
  transliterateLyrics: (recordingId: string) =>
    ipcRenderer.invoke('lyrics:transliterate', recordingId),
  listRecordingSources: (recordingId: string) => ipcRenderer.invoke('source:list', recordingId),
  openSourcePage: (url: string) => ipcRenderer.invoke('source:open-page', url),
  startDownload: (recordingId: string, sourceId: string, title: string, artists: string[]) =>
    ipcRenderer.invoke('download:start', recordingId, sourceId, title, artists),
  cancelDownload: (taskId: string) => ipcRenderer.invoke('download:cancel', taskId),
  listDownloads: (page: number, size: number) => ipcRenderer.invoke('download:list', page, size),
  getDownload: (taskId: string) => ipcRenderer.invoke('download:get', taskId),
  getLocalMusicSettings: () => ipcRenderer.invoke('local-music:get-settings'),
  chooseLocalMusicDirectory: () => ipcRenderer.invoke('local-music:choose-directory'),
  updateLocalMusicSettings: (directory: string) =>
    ipcRenderer.invoke('local-music:update-settings', directory),
  listLocalFiles: (recordingId?: string | null) =>
    ipcRenderer.invoke('local-music:list-files', recordingId ?? null),
  importLocalFile: (recordingId: string, title: string, artists: string[]) =>
    ipcRenderer.invoke('local-music:import', recordingId, title, artists),
  importLocalRecording: () => ipcRenderer.invoke('local-music:import-new'),
  openLocalFileFolder: (fileId: string) => ipcRenderer.invoke('local-music:open-folder', fileId),
  removeLocalFile: (fileId: string, deleteFile: boolean) =>
    ipcRenderer.invoke('local-music:remove', fileId, deleteFile),
  onDownloadUpdate: (callback: (event: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, payload: unknown) => callback(payload);
    ipcRenderer.on('download:update', listener);
    return () => ipcRenderer.removeListener('download:update', listener);
  },
  generateLyricsDraft: (input: unknown) => ipcRenderer.invoke('lyrics-draft:generate', input),
  listLyricsDrafts: (page: number, size: number, recordingId?: string | null) =>
    ipcRenderer.invoke('lyrics-draft:list', page, size, recordingId ?? null),
  getLyricsDraft: (draftId: string) => ipcRenderer.invoke('lyrics-draft:get', draftId),
  updateLyricsDraft: (draftId: string, content: string) =>
    ipcRenderer.invoke('lyrics-draft:update', draftId, content),
  deleteLyricsDraft: (draftId: string) => ipcRenderer.invoke('lyrics-draft:delete', draftId),
  getSettings: () => ipcRenderer.invoke('settings:get'),
  updateSettings: (lyrics: unknown, providers: unknown, translation?: unknown, aiLyrics?: unknown,
                   recognition?: unknown) =>
    ipcRenderer.invoke('settings:update', lyrics, providers, translation ?? null, aiLyrics ?? null,
      recognition ?? null),
  listWebContexts: (page: number, size: number, recordingId?: string | null) =>
    ipcRenderer.invoke('web-context:list', page, size, recordingId ?? null),
  getWebContext: (contextId: string) => ipcRenderer.invoke('web-context:get', contextId),
  linkWebContext: (contextId: string, recordingId: string) =>
    ipcRenderer.invoke('web-context:link', contextId, recordingId),
  unlinkWebContext: (contextId: string) => ipcRenderer.invoke('web-context:unlink', contextId),
  openWebContext: (contextId: string) => ipcRenderer.invoke('web-context:open', contextId),
  getExtensionPairing: () => ipcRenderer.invoke('extension:pairing'),
  regenerateExtensionPairing: () => ipcRenderer.invoke('extension:regenerate'),
  getServiceStatus: () => ipcRenderer.invoke('service:status'),
  // 系统音频采集：状态、授权与启停都在主进程执行，渲染进程只读投影后的状态
  getCaptureStatus: () => ipcRenderer.invoke('capture:status'),
  getCaptureConsent: () => ipcRenderer.invoke('capture:consent'),
  grantCaptureConsent: () => ipcRenderer.invoke('capture:consent-grant'),
  revokeCaptureConsent: () => ipcRenderer.invoke('capture:consent-revoke'),
  startCapture: () => ipcRenderer.invoke('capture:start'),
  stopCapture: () => ipcRenderer.invoke('capture:stop'),
  refreshCaptureTask: () => ipcRenderer.invoke('capture:refresh-task'),
  getRecognizerAvailability: () => ipcRenderer.invoke('capture:recognizer'),
  // 补全与试听：渲染进程只拿投影结果与 app:// 地址，第三方 URL 与令牌都留在主进程
  enrichCandidate: (recognitionId: string, candidateId: string) =>
    ipcRenderer.invoke('preview:enrich', recognitionId, candidateId),
  describePreview: (recognitionId: string, candidateId: string, force = false) =>
    ipcRenderer.invoke('preview:describe', recognitionId, candidateId, force),
  getPreviewStreamUrl: (candidateId: string) =>
    ipcRenderer.invoke('preview:stream-url', candidateId),
  stopPreview: (candidateId?: string) => ipcRenderer.invoke('preview:stop', candidateId),
  getPreviewCover: (recognitionId: string, candidateId: string, size = 500) =>
    ipcRenderer.invoke('preview:cover', recognitionId, candidateId, size),
  openStorePage: (candidateId: string) => ipcRenderer.invoke('preview:open-store', candidateId),
  onPreviewReleased: (callback: (event: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, payload: unknown) => callback(payload);
    ipcRenderer.on('preview:released', listener);
    return () => ipcRenderer.removeListener('preview:released', listener);
  },
  resolvePlayback: (recordingId: string) => ipcRenderer.invoke('playback:resolve', recordingId),
  stopPlayback: (recordingId?: string) =>
    ipcRenderer.invoke('playback:stop', recordingId ?? null),
  onPlaybackStopRequested: (callback: (payload: { reason: string }) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, payload: { reason: string }) => callback(payload);
    ipcRenderer.on('playback:stop-requested', listener);
    return () => ipcRenderer.removeListener('playback:stop-requested', listener);
  },
  getAppInfo: () => ipcRenderer.invoke('app:info'),
  showPanel: () => ipcRenderer.invoke('panel:show'),
  hidePanel: () => ipcRenderer.invoke('panel:hide'),
  quitApp: () => ipcRenderer.invoke('app:quit'),
  openWorkbench: (page?: string, recognitionId?: string | null) =>
    ipcRenderer.invoke('app:open-workbench', page ?? 'home', recognitionId ?? null),
  onNavigate: (callback: (payload: { page: string; recognitionId: string | null }) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, payload: { page: string; recognitionId: string | null }) =>
      callback(payload);
    ipcRenderer.on('navigate', listener);
    return () => ipcRenderer.removeListener('navigate', listener);
  },
  onStatus: (callback: (status: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, status: unknown) => callback(status);
    ipcRenderer.on('backend:status', listener);
    return () => ipcRenderer.removeListener('backend:status', listener);
  },
  onCaptureStatus: (callback: (status: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, status: unknown) => callback(status);
    ipcRenderer.on('capture:status', listener);
    return () => ipcRenderer.removeListener('capture:status', listener);
  },
  versions: {
    electron: process.versions.electron,
    node: process.versions.node,
    chrome: process.versions.chrome
  }
};

contextBridge.exposeInMainWorld('musicbridge', api);
