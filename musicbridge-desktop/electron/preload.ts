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
  // 认证接口只暴露公开状态；token 始终保留在主进程
  login: (username: string, password: string) => ipcRenderer.invoke('auth:login', username, password),
  logout: () => ipcRenderer.invoke('auth:logout'),
  getAuthStatus: () => ipcRenderer.invoke('auth:status'),
  requestApi: (method: string, path: string) => ipcRenderer.invoke('api:request', method, path),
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
  onStatus: (callback: (status: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, status: unknown) => callback(status);
    ipcRenderer.on('backend:status', listener);
    return () => ipcRenderer.removeListener('backend:status', listener);
  },
  onAuthStatus: (callback: (status: unknown) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, status: unknown) => callback(status);
    ipcRenderer.on('auth:status', listener);
    return () => ipcRenderer.removeListener('auth:status', listener);
  },
  versions: {
    electron: process.versions.electron,
    node: process.versions.node,
    chrome: process.versions.chrome
  }
};

contextBridge.exposeInMainWorld('musicbridge', api);
