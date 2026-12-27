import { app, BrowserWindow, globalShortcut, ipcMain, protocol, shell } from 'electron';
import { writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  createLogger,
  describeError,
  evidencePath,
  resolveLogDir,
  type Logger,
  type LogDirCandidate
} from './logging';
import { ConfigStore } from './config';
import { BackendSupervisor, cleanupStaleBackend, type RuntimeStatus } from './backend';
import { AuthManager } from './auth';
import { ClipUploader } from './clips';
import { RecognitionClient } from './recognitions';
import { CaptureConsentStore } from './capture/consent';
import { CaptureController, type CaptureStatus } from './capture/controller';
import { RecognizerProbe } from './providers';
import { PanelController } from './panel';
import { PreviewController } from './preview';
import { PREVIEW_SCHEME } from './preview-descriptor';
import {
  LOCAL_PLAYBACK_HOST,
  ONLINE_PLAYBACK_HOST,
  PlaybackController
} from './playback';
import { TrayController, type TrayState } from './tray';
import { LocalMusicStore } from './local-music-store';
import { LocalMusicService } from './local-music';
import { DownloadManager } from './downloads';
import type { DownloadUpdateEvent } from './local-music-policy';

// 试听音频走自定义协议：必须显式声明为 standard/stream，<audio> 才能发起带 Range 的请求。
// 该调用必须发生在 app ready 之前，因此放在模块顶层。
protocol.registerSchemesAsPrivileged([
  {
    scheme: PREVIEW_SCHEME,
    privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true, bypassCSP: true }
  }
]);

const appRoot = resolve(__dirname, '..');
const projectRoot = resolve(appRoot, '..');

// 单实例锁：必须在 app ready 之前获取。拿不到锁的实例立即退出，
// 不初始化窗口、不拉起后端，避免出现两个后端争抢同一端口。
const hasSingleInstanceLock = app.requestSingleInstanceLock();
if (!hasSingleInstanceLock) {
  // 已有实例在运行：立即退出，不初始化窗口、不拉起后端，锁的释放交给 Electron 生命周期
  app.quit();
}

// 日志与证据目录在应用初始化阶段解析，模块顶层不再直接 mkdir：
// 目录不可写时逐级降级，全部失败则进入无文件日志模式，应用仍须正常启动。
let evidenceDir: string | null = null;
let logger: Logger = { file: null, log: fallbackLog };

function fallbackLog(message: string): void {
  console.error(`[${new Date().toISOString()}] ${message}`);
}

function stamp(): string {
  return new Date().toISOString().replace(/[:.]/g, '-');
}

/** 发布包优先 userData/logs，可降级到 app.getPath('logs') 与临时目录；开发态先写仓库 evidence 目录 */
function initLogging(): void {
  const onError = (message: string): void => fallbackLog(message);
  let userDataLogs: string | null = null;
  try {
    userDataLogs = join(app.getPath('userData'), 'logs');
  } catch (error) {
    onError(`读取 userData 目录失败：${describeError(error)}`);
  }
  let electronLogs: string | null = null;
  try {
    electronLogs = app.getPath('logs');
  } catch (error) {
    onError(`读取系统日志目录失败：${describeError(error)}`);
  }

  const candidates: LogDirCandidate[] = [];
  if (!app.isPackaged) {
    candidates.push({ label: 'project evidence', dir: join(projectRoot, 'evidence', 'phase1.4') });
  }
  if (userDataLogs) {
    candidates.push({ label: 'userData/logs', dir: userDataLogs });
  }
  if (electronLogs) {
    candidates.push({ label: 'app.getPath(logs)', dir: electronLogs });
  }
  candidates.push({ label: 'temp', dir: join(tmpdir(), 'MusicBridge-logs') });

  evidenceDir = resolveLogDir(candidates, onError);
  logger = createLogger(evidenceDir, `desktop-main-${stamp()}.log`);
  if (evidenceDir) {
    log(`日志与证据目录：${evidenceDir}`);
  } else {
    fallbackLog('所有候选日志目录都不可用，进入无文件日志模式（仅输出 stderr）；应用继续启动');
  }
}

function log(message: string): void {
  logger.log(message);
}

let mainWindow: BrowserWindow | null = null;
let supervisor: BackendSupervisor | null = null;
let authManager: AuthManager | null = null;
let clipUploader: ClipUploader | null = null;
let recognitionClient: RecognitionClient | null = null;
let captureController: CaptureController | null = null;
let panelController: PanelController | null = null;
let previewController: PreviewController | null = null;
let playbackController: PlaybackController | null = null;
let trayController: TrayController | null = null;
let localMusicStore: LocalMusicStore | null = null;
let localMusicService: LocalMusicService | null = null;
let downloadManager: DownloadManager | null = null;
let firstUpCaptured = false;
/** 应用是否已进入真正退出流程：区分隐藏面板/最小化与退出应用 */
let quitInProgress = false;
let quitReason = '';
let quitCleanupDone = false;

const CAPTURE_SHORTCUT = 'Control+Shift+M';
let captureShortcutRegistered = false;

const RENDERER_DEV_URL = process.env.ELECTRON_RENDERER_URL;
const panelPage = RENDERER_DEV_URL
  ? `${RENDERER_DEV_URL}/panel.html`
  : join(appRoot, 'dist', 'panel.html');
const capturePage = RENDERER_DEV_URL
  ? `${RENDERER_DEV_URL}/capture.html`
  : join(appRoot, 'dist', 'capture.html');

/** 采集状态同时广播给工作台与悬浮面板，并按状态刷新托盘 */
function broadcastCapture(status: CaptureStatus): void {
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('capture:status', status);
  }
  panelController?.broadcast('capture:status', status);
  trayController?.update(describeTrayState(status), status.message);
}

function describeTrayState(status: CaptureStatus): TrayState {
  if (status.state === 'ERROR') {
    return 'ERROR';
  }
  if (
    status.state === 'REQUESTING' ||
    status.state === 'CAPTURING' ||
    status.state === 'UPLOADING'
  ) {
    return 'CAPTURING';
  }
  return supervisor?.getStatus().state === 'UP' ? 'IDLE' : 'OFFLINE';
}

function togglePanel(): void {
  const visible = panelController?.toggle() ?? false;
  log(`快捷键 ${CAPTURE_SHORTCUT} 触发布局切换，面板可见=${visible}`);
}

/**
 * 停止试听并通知面板。
 * 隐藏面板、开始录音、切换候选、退出应用都走这里：既释放主进程资源，
 * 也让面板清空 <audio>，避免再次显示时自动续播或留下后台播放。
 */
function releasePreview(reason: string): void {
  previewController?.releaseAll(reason);
  panelController?.broadcast('preview:released', {
    reason,
    releasedAt: new Date().toISOString()
  });
}

function broadcast(status: RuntimeStatus): void {
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('backend:status', status);
  }
  if (captureController) {
    trayController?.update(describeTrayState(captureController.getStatus()), status.message);
  }
  if (status.state === 'UP' && !firstUpCaptured) {
    firstUpCaptured = true;
    setTimeout(() => void capture('window-ready'), 1000);
  }
}

/**
 * 唯一退出入口：托盘、界面按钮、主窗口关闭、终端信号都走这里。
 * 隐藏面板不会调用本函数；只有明确退出才触发 before-quit 清理。
 */
function requestQuit(reason: string): void {
  if (quitInProgress) {
    log(`退出流程已在进行中，忽略重复请求：${reason}`);
    return;
  }
  quitInProgress = true;
  quitReason = reason;
  log(`开始退出 MusicBridge：${reason}`);
  app.quit();
}

function createWindow(): void {
  mainWindow = new BrowserWindow({
    width: 1180,
    height: 780,
    minWidth: 900,
    minHeight: 620,
    title: 'MusicBridge',
    backgroundColor: '#F5EEDF',
    webPreferences: {
      preload: join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  mainWindow.removeMenu();

  mainWindow.webContents.on('did-fail-load', (_event, code, description, url) => {
    log(`页面加载失败 code=${code} description=${description} url=${url}`);
  });
  mainWindow.webContents.on('did-finish-load', () => {
    log('渲染页面加载完成');
    setTimeout(() => void capture('window-startup'), 1200);
  });

  const devUrl = process.env.ELECTRON_RENDERER_URL;
  if (devUrl) {
    log(`加载开发服务器 ${devUrl}`);
    void mainWindow.loadURL(devUrl);
  } else {
    log('加载本地构建产物 dist/index.html');
    void mainWindow.loadFile(join(appRoot, 'dist', 'index.html'));
  }

  // 关闭主窗口 = 真正退出应用；隐藏面板仅隐藏悬浮窗，不触发退出
  mainWindow.on('close', (event) => {
    if (!quitInProgress) {
      event.preventDefault();
      requestQuit('关闭主窗口');
    }
  });
  mainWindow.on('minimize', () => {
    log('主窗口已最小化到任务栏（应用与后端继续运行）');
  });
  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

async function capture(tag: string): Promise<string | null> {
  if (!mainWindow || mainWindow.isDestroyed()) {
    return null;
  }
  try {
    const image = await mainWindow.webContents.capturePage();
    const file = evidencePath(evidenceDir, `${tag}-${stamp()}.png`);
    if (!file) {
      log('没有可用的证据目录，跳过窗口截图');
      return null;
    }
    writeFileSync(file, image.toPNG());
    log(`窗口截图已保存 ${file}`);
    return file;
  } catch (error) {
    log(`窗口截图失败 ${error instanceof Error ? error.message : String(error)}`);
    return null;
  }
}

function registerIpc(
  store: ConfigStore,
  supervisorRef: BackendSupervisor,
  clipsRef: ClipUploader,
  recognitionRef: RecognitionClient,
  captureRef: CaptureController,
  panelRef: PanelController,
  recognizerRef: RecognizerProbe,
  previewRef: PreviewController,
  playbackRef: PlaybackController,
  localMusicRef: LocalMusicService,
  localStoreRef: LocalMusicStore,
  downloadRef: DownloadManager
): void {
  ipcMain.handle('config:get', () => store.get());

  ipcMain.handle('config:update-api-base-url', async (_event, raw: unknown) => {
    if (typeof raw !== 'string') {
      throw new Error('API Base URL 必须是字符串');
    }
    const config = store.setApiBaseUrl(raw);
    log(`API Base URL 已更新为 ${config.apiBaseUrl}`);
    await supervisorRef.refreshNow();
    return config;
  });

  ipcMain.handle('status:get', () => supervisorRef.getStatus());
  ipcMain.handle('status:refresh', () => supervisorRef.refreshNow());
  ipcMain.handle('backend:start', () => supervisorRef.startBackend());
  ipcMain.handle('backend:stop', () => supervisorRef.stopBackend());
  ipcMain.handle('evidence:capture', () => capture('window-manual'));
  ipcMain.handle('evidence:get-dir', () => evidenceDir ?? '');

  // 文件导入：文件路径只保留在主进程，渲染进程只拿到展示用信息
  ipcMain.handle('clip:select', () => clipsRef.selectFile(mainWindow));
  ipcMain.handle('clip:selection', () => clipsRef.getSelection());
  ipcMain.handle('consent:create', (_event, retentionDays: unknown) => {
    if (typeof retentionDays !== 'number') {
      throw new Error('保留天数必须是数字');
    }
    return clipsRef.createConsent(retentionDays);
  });
  ipcMain.handle('clip:upload', (_event, consentId: unknown) => {
    if (typeof consentId !== 'string') {
      throw new Error('授权 ID 必须是字符串');
    }
    return clipsRef.uploadClip(consentId);
  });

  // 识曲与曲库：参数只做类型校验，请求与令牌均由主进程处理
  ipcMain.handle('recognition:submit', (_event, clipId: unknown, consentId: unknown) => {
    if (typeof clipId !== 'string' || typeof consentId !== 'string') {
      throw new Error('clipId 与 consentId 必须是字符串');
    }
    return recognitionRef.submit(clipId, consentId);
  });
  ipcMain.handle('recognition:get', (_event, recognitionId: unknown) => {
    if (typeof recognitionId !== 'string') {
      throw new Error('recognitionId 必须是字符串');
    }
    return recognitionRef.get(recognitionId);
  });
  ipcMain.handle(
    'recognition:confirm',
    (_event, recognitionId: unknown, candidateId: unknown, addToLibrary: unknown) => {
      if (typeof recognitionId !== 'string' || typeof candidateId !== 'string') {
        throw new Error('recognitionId 与 candidateId 必须是字符串');
      }
      if (typeof addToLibrary !== 'boolean') {
        throw new Error('addToLibrary 必须是布尔值');
      }
      return recognitionRef.confirm(recognitionId, candidateId, addToLibrary);
    }
  );
  ipcMain.handle('library:list', (_event, page: unknown, size: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    return recognitionRef.listLibrary(page, size);
  });
  ipcMain.handle('library:get', (_event, recordingId: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return recognitionRef.getLibraryRecording(recordingId);
  });
  ipcMain.handle('library:favorite', (_event, recordingId: unknown, favorite: unknown) => {
    if (typeof recordingId !== 'string' || typeof favorite !== 'boolean') {
      throw new Error('recordingId 必须是字符串且 favorite 必须是布尔值');
    }
    return recognitionRef.setFavorite(recordingId, favorite);
  });
  ipcMain.handle('library:remove', async (_event, recordingId: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    const outcome = await recognitionRef.removeFromLibrary(recordingId);
    if (!outcome.ok) {
      return outcome;
    }
    playbackRef.stop(recordingId);
    const files = localStoreRef.listFiles(recordingId);
    for (const file of files) {
      try {
        localStoreRef.removeFile(file.id);
      } catch (error) {
        log(`清理本地索引失败 fileId=${file.id}：${error instanceof Error ? error.message : String(error)}`);
      }
    }
    log(`已从曲库移除歌曲 recordingId=${recordingId}，清理本地索引 ${files.length} 条（不删除本机音频文件）`);
    return outcome;
  });
  ipcMain.handle('library:list-favorites', (_event, page: unknown, size: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    return recognitionRef.listFavorites(page, size);
  });
  ipcMain.handle('recognition-history:list', (_event, page: unknown, size: unknown, status: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    if (status !== undefined && status !== null && typeof status !== 'string') {
      throw new Error('status 必须是字符串');
    }
    return recognitionRef.listRecognitionHistory(page, size, typeof status === 'string' ? status : null);
  });
  ipcMain.handle('playlist:list', () => recognitionRef.listPlaylists());
  ipcMain.handle('playlist:create', (_event, title: unknown) => {
    if (typeof title !== 'string') {
      throw new Error('title 必须是字符串');
    }
    return recognitionRef.createPlaylist(title);
  });
  ipcMain.handle('playlist:rename', (_event, playlistId: unknown, title: unknown) => {
    if (typeof playlistId !== 'string' || typeof title !== 'string') {
      throw new Error('playlistId 与 title 必须是字符串');
    }
    return recognitionRef.renamePlaylist(playlistId, title);
  });
  ipcMain.handle('playlist:delete', (_event, playlistId: unknown) => {
    if (typeof playlistId !== 'string') {
      throw new Error('playlistId 必须是字符串');
    }
    return recognitionRef.deletePlaylist(playlistId);
  });
  ipcMain.handle('playlist:items', (_event, playlistId: unknown, page: unknown, size: unknown) => {
    if (typeof playlistId !== 'string' || typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('playlistId 必须是字符串且 page/size 必须是数字');
    }
    return recognitionRef.listPlaylistItems(playlistId, page, size);
  });
  ipcMain.handle('playlist:item-add', (_event, playlistId: unknown, recordingId: unknown) => {
    if (typeof playlistId !== 'string' || typeof recordingId !== 'string') {
      throw new Error('playlistId 与 recordingId 必须是字符串');
    }
    return recognitionRef.addPlaylistItem(playlistId, recordingId);
  });
  ipcMain.handle('playlist:item-remove', (_event, playlistId: unknown, recordingId: unknown) => {
    if (typeof playlistId !== 'string' || typeof recordingId !== 'string') {
      throw new Error('playlistId 与 recordingId 必须是字符串');
    }
    return recognitionRef.removePlaylistItem(playlistId, recordingId);
  });
  ipcMain.handle('lyrics:get', (_event, recordingId: unknown, language: unknown, preferSynced: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    if (language !== undefined && language !== null && typeof language !== 'string') {
      throw new Error('language 必须是字符串');
    }
    if (preferSynced !== undefined && preferSynced !== null && typeof preferSynced !== 'boolean') {
      throw new Error('preferSynced 必须是布尔值');
    }
    return recognitionRef.getLyrics(recordingId, typeof language === 'string' ? language : null,
      typeof preferSynced === 'boolean' ? preferSynced : null);
  });
  ipcMain.handle('lyrics:variants', (_event, recordingId: unknown, targetLanguage: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    if (targetLanguage !== undefined && targetLanguage !== null && typeof targetLanguage !== 'string') {
      throw new Error('targetLanguage 必须是字符串');
    }
    return recognitionRef.getLyricsVariants(recordingId,
      typeof targetLanguage === 'string' ? targetLanguage : null);
  });
  ipcMain.handle('lyrics:translate', (_event, recordingId: unknown, targetLanguage: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    if (targetLanguage !== undefined && targetLanguage !== null && typeof targetLanguage !== 'string') {
      throw new Error('targetLanguage 必须是字符串');
    }
    return recognitionRef.translateLyrics(recordingId,
      typeof targetLanguage === 'string' ? targetLanguage : null);
  });
  ipcMain.handle('lyrics:transliterate', (_event, recordingId: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return recognitionRef.transliterateLyrics(recordingId);
  });
  ipcMain.handle('lyrics-draft:list', (_event, page: unknown, size: unknown, recordingId: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    if (recordingId !== undefined && recordingId !== null && typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return recognitionRef.listLyricsDrafts(page, size, typeof recordingId === 'string' ? recordingId : null);
  });
  ipcMain.handle('lyrics-draft:generate', (_event, input: unknown) => {
    if (typeof input !== 'object' || input === null) {
      throw new Error('生成参数必须是对象');
    }
    const record = input as Record<string, unknown>;
    if (typeof record.theme !== 'string' || typeof record.targetLanguage !== 'string') {
      throw new Error('theme 与 targetLanguage 必须是字符串');
    }
    const optionalString = (value: unknown, field: string): string | null => {
      if (value === undefined || value === null) {
        return null;
      }
      if (typeof value !== 'string') {
        throw new Error(`${field} 必须是字符串`);
      }
      return value;
    };
    const recordingId = optionalString(record.recordingId, 'recordingId');
    if (recordingId !== null && !/^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/.test(recordingId)) {
      throw new Error('recordingId 不是合法 UUID');
    }
    return recognitionRef.generateLyricsDraft({
      recordingId,
      theme: record.theme,
      targetLanguage: record.targetLanguage,
      mood: optionalString(record.mood, 'mood'),
      style: optionalString(record.style, 'style'),
      structure: optionalString(record.structure, 'structure')
    });
  });
  ipcMain.handle('lyrics-draft:get', (_event, draftId: unknown) => {
    if (typeof draftId !== 'string') {
      throw new Error('draftId 必须是字符串');
    }
    return recognitionRef.getLyricsDraft(draftId);
  });
  ipcMain.handle('lyrics-draft:update', (_event, draftId: unknown, content: unknown) => {
    if (typeof draftId !== 'string' || typeof content !== 'string') {
      throw new Error('draftId 与 content 必须是字符串');
    }
    return recognitionRef.updateLyricsDraft(draftId, content);
  });
  ipcMain.handle('lyrics-draft:delete', (_event, draftId: unknown) => {
    if (typeof draftId !== 'string') {
      throw new Error('draftId 必须是字符串');
    }
    return recognitionRef.deleteLyricsDraft(draftId);
  });
  ipcMain.handle('settings:get', () => recognitionRef.getSettings());
  ipcMain.handle('settings:update', (_event, lyrics: unknown, providers: unknown, translation: unknown,
                                     aiLyrics: unknown, recognition: unknown) => {
    const lyricsRecord = typeof lyrics === 'object' && lyrics !== null
      ? lyrics as Record<string, unknown> : null;
    if (!lyricsRecord || typeof lyricsRecord.language !== 'string'
        || typeof lyricsRecord.preferSynced !== 'boolean') {
      throw new Error('lyrics 必须包含 language 与 preferSynced');
    }
    if (!Array.isArray(providers)) {
      throw new Error('providers 必须是数组');
    }
    const updates = providers.map((raw) => {
      const record = typeof raw === 'object' && raw !== null ? raw as Record<string, unknown> : null;
      if (!record || typeof record.providerId !== 'string' || typeof record.enabled !== 'boolean'
          || typeof record.priority !== 'number') {
        throw new Error('providers 条目不合法');
      }
      return { providerId: record.providerId, enabled: record.enabled, priority: record.priority };
    });
    let translationUpdate: { provider?: string; targetLanguage?: string; deeplApiKey?: string } | undefined;
    if (translation !== undefined && translation !== null) {
      const record = typeof translation === 'object' ? translation as Record<string, unknown> : null;
      if (!record) {
        throw new Error('translation 必须是对象');
      }
      translationUpdate = {};
      if (record.provider !== undefined) {
        if (typeof record.provider !== 'string') {
          throw new Error('translation.provider 必须是字符串');
        }
        translationUpdate.provider = record.provider;
      }
      if (record.targetLanguage !== undefined) {
        if (typeof record.targetLanguage !== 'string') {
          throw new Error('translation.targetLanguage 必须是字符串');
        }
        translationUpdate.targetLanguage = record.targetLanguage;
      }
      if (record.deeplApiKey !== undefined) {
        if (typeof record.deeplApiKey !== 'string') {
          throw new Error('translation.deeplApiKey 必须是字符串');
        }
        translationUpdate.deeplApiKey = record.deeplApiKey;
      }
    }
    let aiUpdate: { enabled?: boolean; baseUrl?: string; model?: string; apiKey?: string } | undefined;
    if (aiLyrics !== undefined && aiLyrics !== null) {
      const record = typeof aiLyrics === 'object' ? aiLyrics as Record<string, unknown> : null;
      if (!record) {
        throw new Error('aiLyrics 必须是对象');
      }
      aiUpdate = {};
      if (record.enabled !== undefined) {
        if (typeof record.enabled !== 'boolean') {
          throw new Error('aiLyrics.enabled 必须是布尔值');
        }
        aiUpdate.enabled = record.enabled;
      }
      if (record.baseUrl !== undefined) {
        if (typeof record.baseUrl !== 'string') {
          throw new Error('aiLyrics.baseUrl 必须是字符串');
        }
        aiUpdate.baseUrl = record.baseUrl;
      }
      if (record.model !== undefined) {
        if (typeof record.model !== 'string') {
          throw new Error('aiLyrics.model 必须是字符串');
        }
        aiUpdate.model = record.model;
      }
      if (record.apiKey !== undefined) {
        if (typeof record.apiKey !== 'string') {
          throw new Error('aiLyrics.apiKey 必须是字符串');
        }
        aiUpdate.apiKey = record.apiKey;
      }
    }
    let recognitionUpdate: {
      apiKey?: string;
      acrCloud?: { accessKey?: string; accessSecret?: string; host?: string };
    } | undefined;
    if (recognition !== undefined && recognition !== null) {
      const record = typeof recognition === 'object' ? recognition as Record<string, unknown> : null;
      if (!record) {
        throw new Error('recognition 必须是对象');
      }
      recognitionUpdate = {};
      if (record.apiKey !== undefined) {
        if (typeof record.apiKey !== 'string') {
          throw new Error('recognition.apiKey 必须是字符串');
        }
        recognitionUpdate.apiKey = record.apiKey;
      }
      if (record.acrCloud !== undefined && record.acrCloud !== null) {
        const acr = typeof record.acrCloud === 'object'
          ? record.acrCloud as Record<string, unknown> : null;
        if (!acr) {
          throw new Error('recognition.acrCloud 必须是对象');
        }
        const acrUpdate: { accessKey?: string; accessSecret?: string; host?: string } = {};
        for (const field of ['accessKey', 'accessSecret', 'host'] as const) {
          if (acr[field] !== undefined) {
            if (typeof acr[field] !== 'string') {
              throw new Error(`recognition.acrCloud.${field} 必须是字符串`);
            }
            acrUpdate[field] = acr[field] as string;
          }
        }
        recognitionUpdate.acrCloud = acrUpdate;
      }
    }
    return recognitionRef.updateSettings(
      { language: lyricsRecord.language, preferSynced: lyricsRecord.preferSynced },
      updates,
      translationUpdate,
      aiUpdate,
      recognitionUpdate
    );
  });

  // M8 网页上下文、扩展配对与服务状态：全部经主进程附加令牌，渲染进程只拿投影结果
  ipcMain.handle('web-context:list', (_event, page: unknown, size: unknown, recordingId: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    if (recordingId !== undefined && recordingId !== null && typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return recognitionRef.listWebContexts(page, size, typeof recordingId === 'string' ? recordingId : null);
  });
  ipcMain.handle('web-context:get', (_event, contextId: unknown) => {
    if (typeof contextId !== 'string') {
      throw new Error('contextId 必须是字符串');
    }
    return recognitionRef.getWebContext(contextId);
  });
  ipcMain.handle('web-context:link', (_event, contextId: unknown, recordingId: unknown) => {
    if (typeof contextId !== 'string' || typeof recordingId !== 'string') {
      throw new Error('contextId 与 recordingId 必须是字符串');
    }
    return recognitionRef.linkWebContext(contextId, recordingId);
  });
  ipcMain.handle('web-context:unlink', (_event, contextId: unknown) => {
    if (typeof contextId !== 'string') {
      throw new Error('contextId 必须是字符串');
    }
    return recognitionRef.unlinkWebContext(contextId);
  });
  ipcMain.handle('web-context:open', async (_event, contextId: unknown) => {
    if (typeof contextId !== 'string') {
      throw new Error('contextId 必须是字符串');
    }
    const outcome = await recognitionRef.getWebContext(contextId);
    if (!outcome.ok || !outcome.context) {
      return { ok: false, error: outcome.error?.message ?? '网页上下文不存在' };
    }
    let parsed: URL;
    try {
      parsed = new URL(outcome.context.pageUrl);
    } catch {
      return { ok: false, error: '网页 URL 格式非法' };
    }
    if ((parsed.protocol !== 'http:' && parsed.protocol !== 'https:') || parsed.username || parsed.password) {
      return { ok: false, error: '只允许打开 http/https 网页' };
    }
    await shell.openExternal(parsed.toString());
    return { ok: true, error: null };
  });
  ipcMain.handle('extension:pairing', () => recognitionRef.getExtensionPairing());
  ipcMain.handle('extension:regenerate', () => recognitionRef.regenerateExtensionPairing());
  ipcMain.handle('service:status', () => recognitionRef.getServiceStatus());

  // 系统音频采集：状态机与采集窗口都在主进程，渲染进程只能读投影后的状态
  ipcMain.handle('capture:status', () => captureRef.getStatus());
  ipcMain.handle('capture:consent', () => captureRef.getConsent());
  ipcMain.handle('capture:consent-grant', () => captureRef.grantConsent());
  ipcMain.handle('capture:consent-revoke', () => captureRef.revokeConsent());
  // 开始录音前先停掉试听：否则 loopback 会把 MusicBridge 自己的声音录进片段
  ipcMain.handle('capture:start', () => {
    releasePreview('开始录音');
    // 录音前让主界面播放器也停止，避免 loopback 把 MusicBridge 自己的声音录进片段
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('playback:stop-requested', { reason: '开始录音' });
    }
    return captureRef.start();
  });
  ipcMain.handle('capture:stop', () => captureRef.stop('已手动停止采集'));
  ipcMain.handle('capture:refresh-task', () => captureRef.refreshTask());
  ipcMain.handle('capture:recognizer', () => recognizerRef.describe());

  // 补全与试听：参数只做类型校验，令牌与上游请求都留在主进程
  ipcMain.handle('preview:enrich', (_event, recognitionId: unknown, candidateId: unknown) => {
    if (typeof recognitionId !== 'string' || typeof candidateId !== 'string') {
      throw new Error('recognitionId 与 candidateId 必须是字符串');
    }
    return previewRef.enrich(recognitionId, candidateId);
  });
  ipcMain.handle(
    'preview:describe',
    (_event, recognitionId: unknown, candidateId: unknown, force: unknown) => {
      if (typeof recognitionId !== 'string' || typeof candidateId !== 'string') {
        throw new Error('recognitionId 与 candidateId 必须是字符串');
      }
      return previewRef.describe(recognitionId, candidateId, force === true);
    }
  );
  ipcMain.handle('preview:stream-url', (_event, candidateId: unknown) => {
    if (typeof candidateId !== 'string') {
      throw new Error('candidateId 必须是字符串');
    }
    return previewRef.streamUrl(candidateId);
  });
  ipcMain.handle('preview:stop', (_event, candidateId: unknown) => {
    if (typeof candidateId === 'string') {
      previewRef.releaseCandidate(candidateId, '切换试听');
    } else {
      previewRef.releaseAll('面板主动停止');
    }
    return { ok: true };
  });
  ipcMain.handle('preview:cover', (_event, recognitionId: unknown, candidateId: unknown, size: unknown) => {
    if (typeof recognitionId !== 'string' || typeof candidateId !== 'string') {
      throw new Error('recognitionId 与 candidateId 必须是字符串');
    }
    return previewRef.loadCover(recognitionId, candidateId, typeof size === 'number' ? size : 500);
  });
  ipcMain.handle('preview:open-store', (_event, candidateId: unknown) => {
    if (typeof candidateId !== 'string') {
      throw new Error('candidateId 必须是字符串');
    }
    return previewRef.openStorePage(candidateId);
  });

  // 主界面播放器：本地导入歌曲直读本地文件，在线歌曲复用曲库试听端点；不打开悬浮监听面板
  ipcMain.handle('playback:resolve', (_event, recordingId: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return playbackRef.resolve(recordingId);
  });
  ipcMain.handle('playback:stop', (_event, recordingId: unknown) => {
    if (recordingId !== undefined && recordingId !== null && typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串或空');
    }
    return playbackRef.stop(typeof recordingId === 'string' ? recordingId : null);
  });

  // M6 来源、下载任务与本地音乐：文件系统操作只在主进程执行，渲染进程只传受控 ID/参数
  ipcMain.handle('source:open-page', async (_event, rawUrl: unknown) => {
    if (typeof rawUrl !== 'string') {
      throw new Error('url 必须是字符串');
    }
    let parsed: URL;
    try {
      parsed = new URL(rawUrl);
    } catch {
      return { ok: false, error: '链接格式非法' };
    }
    const host = parsed.hostname.toLowerCase();
    const allowedHost = host === 'archive.org' || host.endsWith('.archive.org')
      || host === 'music.apple.com' || host === 'itunes.apple.com'
      || host === 'creativecommons.org' || host === 'www.creativecommons.org';
    if (parsed.protocol !== 'https:' || parsed.username || parsed.password || !allowedHost) {
      return { ok: false, error: '该链接不是允许打开的公开来源页面' };
    }
    await shell.openExternal(parsed.toString());
    return { ok: true, error: null };
  });
  ipcMain.handle('source:list', (_event, recordingId: unknown) => {
    if (typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return recognitionRef.getRecordingSources(recordingId);
  });
  ipcMain.handle('download:start', (_event, recordingId: unknown, sourceId: unknown,
                                    title: unknown, artists: unknown) => {
    if (typeof recordingId !== 'string' || typeof sourceId !== 'string') {
      throw new Error('recordingId 与 sourceId 必须是字符串');
    }
    if (typeof title !== 'string') {
      throw new Error('title 必须是字符串');
    }
    if (!Array.isArray(artists) || artists.some((item) => typeof item !== 'string')) {
      throw new Error('artists 必须是字符串数组');
    }
    return downloadRef.start(recordingId, sourceId, title, artists as string[]);
  });
  ipcMain.handle('download:cancel', (_event, taskId: unknown) => {
    if (typeof taskId !== 'string') {
      throw new Error('taskId 必须是字符串');
    }
    return downloadRef.cancel(taskId);
  });
  ipcMain.handle('download:list', (_event, page: unknown, size: unknown) => {
    if (typeof page !== 'number' || typeof size !== 'number') {
      throw new Error('page 与 size 必须是数字');
    }
    return downloadRef.list(page, size);
  });
  ipcMain.handle('download:get', (_event, taskId: unknown) => {
    if (typeof taskId !== 'string') {
      throw new Error('taskId 必须是字符串');
    }
    return downloadRef.get(taskId);
  });
  ipcMain.handle('local-music:get-settings', () => localMusicRef.getSettings());
  ipcMain.handle('local-music:choose-directory', () => localMusicRef.chooseDirectory(mainWindow));
  ipcMain.handle('local-music:update-settings', (_event, downloadDirectory: unknown) => {
    if (typeof downloadDirectory !== 'string') {
      throw new Error('downloadDirectory 必须是字符串');
    }
    return localMusicRef.updateDirectory(downloadDirectory);
  });
  ipcMain.handle('local-music:list-files', (_event, recordingId: unknown) => {
    if (recordingId !== undefined && recordingId !== null && typeof recordingId !== 'string') {
      throw new Error('recordingId 必须是字符串');
    }
    return localMusicRef.listFiles(typeof recordingId === 'string' ? recordingId : null);
  });
  ipcMain.handle('local-music:import', (_event, recordingId: unknown, title: unknown, artists: unknown) => {
    if (typeof recordingId !== 'string' || typeof title !== 'string') {
      throw new Error('recordingId 与 title 必须是字符串');
    }
    if (!Array.isArray(artists) || artists.some((item) => typeof item !== 'string')) {
      throw new Error('artists 必须是字符串数组');
    }
    return localMusicRef.importExisting(mainWindow, recordingId, title, artists as string[]);
  });
  ipcMain.handle('local-music:open-folder', (_event, fileId: unknown) => {
    if (typeof fileId !== 'string') {
      throw new Error('fileId 必须是字符串');
    }
    return localMusicRef.openContainingFolder(fileId);
  });
  ipcMain.handle('local-music:remove', (_event, fileId: unknown, deleteFile: unknown) => {
    if (typeof fileId !== 'string' || typeof deleteFile !== 'boolean') {
      throw new Error('fileId 必须是字符串且 deleteFile 必须是布尔值');
    }
    return localMusicRef.removeFile(fileId, deleteFile);
  });
  ipcMain.handle('local-music:import-new', () =>
    localMusicRef.importNew(mainWindow, async (metadata) => {
      const outcome = await recognitionRef.importLocalRecording(metadata);
      if (!outcome.ok || !outcome.item) {
        return {
          ok: false,
          recordingId: null,
          error: outcome.error?.message ?? '写入曲库失败'
        };
      }
      return {
        ok: true,
        recordingId: outcome.item.recording.recordingId,
        error: null
      };
    }));

  ipcMain.handle('app:info', () => ({
    captureShortcut: CAPTURE_SHORTCUT,
    captureShortcutRegistered,
    panelVisible: panelRef.isVisible()
  }));
  ipcMain.handle('panel:show', () => panelRef.show());
  ipcMain.handle('panel:hide', () => panelRef.hide());
  ipcMain.handle('app:quit', () => {
    requestQuit('界面退出按钮');
  });
  ipcMain.handle('app:open-workbench', (_event, page: unknown, recognitionId: unknown) => {
    if (!mainWindow || mainWindow.isDestroyed()) {
      return false;
    }
    if (mainWindow.isMinimized()) {
      mainWindow.restore();
    }
    mainWindow.show();
    mainWindow.focus();
    mainWindow.webContents.send('navigate', {
      page: typeof page === 'string' ? page : 'home',
      recognitionId: typeof recognitionId === 'string' ? recognitionId : null
    });
    return true;
  });
}

app.whenReady().then(() => {
  if (!hasSingleInstanceLock) {
    return;
  }
  // 日志目录必须在任何一次 log() 之前解析好，且这里只做降级、不阻断启动
  initLogging();
  const userDataDir = app.getPath('userData');
  const store = new ConfigStore(appRoot, userDataDir);
  const pidFile = join(userDataDir, 'backend.pid');
  log(`Electron ${process.versions.electron} / Node ${process.versions.node} / Chrome ${process.versions.chrome}`);
  log(`本地覆盖配置文件 ${store.getOverrideFile()}`);
  cleanupStaleBackend(pidFile, log);

  authManager = new AuthManager(store, log);
  clipUploader = new ClipUploader(store, authManager, log);
  recognitionClient = new RecognitionClient(store, authManager, log);
  previewController = new PreviewController(store, authManager, log);
  localMusicStore = new LocalMusicStore(app.getPath('userData'));
  playbackController = new PlaybackController(store, authManager, localMusicStore, log);
  localMusicService = new LocalMusicService(localMusicStore,
    join(app.getPath('music'), 'MusicBridge'), log);
  localMusicService.cleanupStaleParts();
  downloadManager = new DownloadManager({
    store,
    auth: authManager,
    client: recognitionClient,
    localMusic: localMusicService,
    localStore: localMusicStore,
    log,
    onUpdate: (event: DownloadUpdateEvent) => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('download:update', event);
      }
    }
  });

  // 音频自定义协议：按 host 区分悬浮面板试听（musicbridge-preview）、
  // 主界面本地播放（musicbridge-local）与主界面在线试听（musicbridge-playback）
  protocol.handle(PREVIEW_SCHEME, (request) => {
    let host = '';
    try {
      host = new URL(request.url).hostname;
    } catch {
      return new Response('bad request', { status: 400 });
    }
    if (host === LOCAL_PLAYBACK_HOST || host === ONLINE_PLAYBACK_HOST) {
      if (!playbackController) {
        return new Response('playback controller unavailable', { status: 503 });
      }
      return host === LOCAL_PLAYBACK_HOST
        ? playbackController.handleLocalProtocolRequest(request)
        : playbackController.handleOnlineProtocolRequest(request);
    }
    if (!previewController) {
      return new Response('preview controller unavailable', { status: 503 });
    }
    return previewController.handleProtocolRequest(request);
  });

  panelController = new PanelController({
    preloadPath: join(__dirname, 'preload.js'),
    pageUrl: panelPage,
    isDev: Boolean(RENDERER_DEV_URL),
    log,
    // 隐藏面板即停止试听与采集，托盘仍是可见出口
    onHide: () => {
      releasePreview('面板已隐藏');
      void captureController?.stop('面板已隐藏，采集已停止');
    }
  });

  const consentStore = new CaptureConsentStore(app.getPath('userData'));
  captureController = new CaptureController({
    consent: consentStore,
    clips: clipUploader,
    recognitions: recognitionClient,
    auth: authManager,
    log,
    broadcast: broadcastCapture,
    preloadPath: join(__dirname, 'capture-preload.js'),
    pageUrl: capturePage,
    isDev: Boolean(RENDERER_DEV_URL)
  });
  log(`采集授权文件 ${consentStore.getFile()} granted=${consentStore.get().granted}`);

  const recognizerProbe = new RecognizerProbe(authManager, log);

  supervisor = new BackendSupervisor(store, appRoot, evidenceDir, broadcast, log, { pidFile });
  registerIpc(
    store,
    supervisor,
    clipUploader,
    recognitionClient,
    captureController,
    panelController,
    recognizerProbe,
    previewController,
    playbackController,
    localMusicService,
    localMusicStore,
    downloadManager
  );
  createWindow();
  supervisor.start();

  trayController = new TrayController({
    log,
    onOpenPanel: () => panelController?.show(),
    onOpenWorkbench: () => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.show();
        mainWindow.focus();
      }
    },
    onStartCapture: () => {
      panelController?.show();
      releasePreview('开始录音');
      void captureController?.start();
    },
    onStopCapture: () => {
      void captureController?.stop('已从托盘停止采集');
    },
    onQuit: () => requestQuit('托盘退出菜单')
  });

  try {
    captureShortcutRegistered = globalShortcut.register(CAPTURE_SHORTCUT, togglePanel);
  } catch (error) {
    captureShortcutRegistered = false;
    log(`全局快捷键注册异常：${error instanceof Error ? error.message : String(error)}`);
  }
  if (!captureShortcutRegistered) {
    log(`全局快捷键 ${CAPTURE_SHORTCUT} 注册失败：可能已被其他程序占用，请通过托盘打开面板`);
  } else {
    log(`全局快捷键 ${CAPTURE_SHORTCUT} 已注册`);
  }
});

// 已运行实例收到第二次启动请求：只恢复并置前现有窗口。
// 托盘最小化时窗口对象仍然存在，因此这里不会创建窗口，也不会再拉起后端。
app.on('second-instance', () => {
  if (!mainWindow || mainWindow.isDestroyed()) {
    return;
  }
  if (mainWindow.isMinimized()) {
    mainWindow.restore();
  }
  mainWindow.show();
  mainWindow.focus();
  log('检测到第二个实例启动，已恢复并置前现有窗口');
});

// 所有窗口关闭时兜底触发统一退出流程；清理动作只在 before-quit 执行一次。
// 注意：注册了 window-all-closed 后 Electron 不再自动退出，因此退出流程中的最后一步必须显式结束进程。
app.on('window-all-closed', () => {
  if (quitInProgress) {
    log('所有窗口已关闭，退出清理已完成，结束进程');
    app.exit(0);
    return;
  }
  requestQuit('所有窗口已关闭');
});

// 终端 / 系统发送的退出信号也走统一清理路径，避免留下无主 Java/Electron 进程
for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.on(signal, () => {
    log(`收到 ${signal}，准备退出`);
    requestQuit(`收到 ${signal} 信号`);
  });
}

app.on('before-quit', () => {
  if (quitCleanupDone) {
    return;
  }
  quitCleanupDone = true;
  log(`执行退出清理：${quitReason || '未记录原因'}`);
  globalShortcut.unregisterAll();
  // 先让面板停止拦截窗口关闭，否则 quit 会被面板的 close 处理取消，进程留在后台
  panelController?.beginQuit();
  // 停止采集（销毁隐藏采集窗口并清理临时片段）与试听（中止上游流并清空缓冲）
  try {
    const captureStatus = captureController?.getStatus();
    void captureController?.stop('应用退出，采集已停止');
    captureController?.dispose();
    if (captureStatus && captureStatus.state !== 'IDLE') {
      log(`退出清理：已停止采集（原状态=${captureStatus.state}）`);
    } else {
      log('退出清理：采集当前未运行');
    }
  } catch (error) {
    log(`退出清理：停止采集失败：${describeError(error)}`);
  }
  try {
    previewController?.dispose();
    panelController?.broadcast('preview:released', {
      reason: '应用退出',
      releasedAt: new Date().toISOString()
    });
    log('退出清理：已释放试听资源');
  } catch (error) {
    log(`退出清理：释放试听失败：${describeError(error)}`);
  }
  try {
    playbackController?.dispose();
    log('退出清理：主界面播放器资源已释放');
  } catch (error) {
    log(`退出清理：释放播放器资源失败：${describeError(error)}`);
  }
  try {
    const cancelled = downloadManager?.shutdown('应用退出') ?? 0;
    log(`退出清理：已中止进行中的下载任务 ${cancelled} 个`);
  } catch (error) {
    log(`退出清理：中止下载任务失败：${describeError(error)}`);
  }
  try {
    const backendCleaned = supervisor?.shutdown() ?? true;
    if (backendCleaned) {
      log('退出清理：本应用启动的后端已结束或无需清理');
    } else {
      log('退出清理：后端进程清理失败，已保留 PID 文件与错误日志，请检查是否仍有 Java 进程存活');
    }
  } catch (error) {
    log(`退出清理：结束后端异常：${describeError(error)}`);
  }
  panelController?.destroy();
  trayController?.destroy();
  log('退出清理：窗口与托盘资源已释放');
});

app.on('will-quit', () => {
  log('MusicBridge 即将退出');
});
