import { app, BrowserWindow, desktopCapturer, ipcMain, type IpcMainEvent } from 'electron';
import { mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { probeDurationMs } from '../audio-duration';
import type { AuthManager } from '../auth';
import type { ClipUploader } from '../clips';
import type { RecognitionClient } from '../recognitions';
import {
  captureStateForRecognition,
  describeRecognitionOutcome,
  isPollDeadlineReached,
  nextPollIntervalMs,
  POLL_DEADLINE_MS,
  POLL_START_INTERVAL_MS
} from '../recognition-policy';
import type { CaptureConsentStore, CaptureConsentState } from './consent';
import {
  analyzePcm,
  CAPTURE_DURATION_MS,
  CAPTURE_SAMPLE_RATE,
  encodeWav,
  nominalDurationMs,
  SILENCE_RMS_THRESHOLD,
  type PcmStats
} from './wav';

/**
 * 采集状态机：IDLE → REQUESTING → CAPTURING → UPLOADING → DONE（片段已提交）
 * → RECOGNIZING → SUCCEEDED / NO_MATCH / FAILED，或轮询到 deadline 时为 TIMEOUT。
 * `DONE` 只表示采集与提交结束，识别结论以识别终态为准。
 */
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
  /** 本地容器读取的时长，用于与服务端实测交叉校验 */
  localDurationMs: number | null;
}

export interface CaptureRecognitionInfo {
  recognitionId: string;
  status: string;
  providerId: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  /** 结果来自 Mock Provider：只能作为链路验证，不代表真实识别成功 */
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

interface WorkerChunkPayload {
  /** 单声道 Float32 PCM（采样率与 sampleRate 一致） */
  pcm: ArrayBuffer;
  frames: number;
  sampleRate: number;
  rms: number;
  peak: number;
}

export interface CaptureControllerDeps {
  consent: CaptureConsentStore;
  clips: ClipUploader;
  recognitions: RecognitionClient;
  auth: AuthManager;
  log: (message: string) => void;
  broadcast: (status: CaptureStatus) => void;
  /** 采集工作窗口的 preload 与页面地址（dist-electron / dist 已构建产物） */
  preloadPath: string;
  pageUrl: string;
  isDev: boolean;
}

const CAPTURE_PARTITION = 'musicbridge-capture';
const WORKER_READY_TIMEOUT_MS = 15000;
const MAX_TEMP_FILES = 3;

/**
 * 系统音频采集会话（主进程）。
 *
 * 状态机：IDLE → REQUESTING → CAPTURING → UPLOADING → DONE（提交完成）
 * → RECOGNIZING → SUCCEEDED / NO_MATCH / FAILED，超时为 TIMEOUT。
 * 音频流只存在于隐藏的采集工作窗口内，主进程拿到的是 10 秒 WAV 字节；
 * 停止（手动 / 撤销授权 / 隐藏面板 / 退出）一律销毁工作窗口并清理临时文件。
 */
export class CaptureController {
  private status: CaptureStatus;
  private worker: BrowserWindow | null = null;
  private workerReady: Promise<void> | null = null;
  private resolveWorkerReady: (() => void) | null = null;
  private elapsedTimer: NodeJS.Timeout | null = null;
  private pollTimer: NodeJS.Timeout | null = null;
  private pollStartedAt = 0;
  private pollIntervalMs = POLL_START_INTERVAL_MS;
  private tempFiles = new Set<string>();
  private readonly tempDir: string;

  constructor(private readonly deps: CaptureControllerDeps) {
    this.tempDir = join(app.getPath('temp'), 'musicbridge-capture');
    mkdirSync(this.tempDir, { recursive: true });
    this.status = {
      state: 'IDLE',
      consentGranted: deps.consent.get().granted,
      message: '未开始监听',
      error: null,
      startedAt: null,
      elapsedMs: 0,
      level: 0,
      peakLevel: 0,
      clip: null,
      recognition: null,
      tempFilesRemaining: 0,
      updatedAt: new Date().toISOString()
    };
    this.registerWorkerIpc();
  }

  getStatus(): CaptureStatus {
    return { ...this.status, consentGranted: this.deps.consent.get().granted };
  }

  getConsent(): CaptureConsentState {
    return this.deps.consent.get();
  }

  grantConsent(): CaptureConsentState {
    const state = this.deps.consent.grant();
    this.deps.log(`采集授权已记录 grantedAt=${state.grantedAt ?? 'N/A'}`);
    this.patch({ consentGranted: true, error: null, message: '已授权采集系统声音，可开始监听' });
    return state;
  }

  async revokeConsent(): Promise<CaptureConsentState> {
    const state = this.deps.consent.revoke();
    this.deps.log('采集授权已撤销，随后立即停止采集');
    await this.stop('已撤销采集授权，采集已停止');
    this.patch({ consentGranted: false, message: '已撤销采集授权：再次开始会被拒绝', error: null });
    return state;
  }

  async start(): Promise<CaptureStatus> {
    const consent = this.deps.consent.get();
    if (!consent.granted) {
      return this.fail('CONSENT_REQUIRED', '尚未授权采集系统声音：请在面板中明确同意后再开始。', false);
    }
    if (this.isActive()) {
      return this.getStatus();
    }
    if (!this.deps.auth.getAccessToken()) {
      return this.fail('UNAUTHENTICATED', '未登录：采集片段需要上传并识别，请先在工作台登录。', false);
    }

    this.clearPoll();
    this.pollStartedAt = 0;
    this.pollIntervalMs = POLL_START_INTERVAL_MS;
    this.patch({
      state: 'REQUESTING',
      message: '正在建立系统音频采集会话…',
      error: null,
      clip: null,
      recognition: null,
      elapsedMs: 0,
      level: 0,
      peakLevel: 0,
      startedAt: new Date().toISOString()
    });

    try {
      const window = await this.ensureWorker();
      window.webContents.send('capture:worker-command', 'begin');
    } catch (error) {
      return this.fail(
        'WORKER_FAILED',
        `采集工作窗口启动失败：${error instanceof Error ? error.message : String(error)}`,
        true
      );
    }
    return this.getStatus();
  }

  async stop(reason = '已停止采集'): Promise<CaptureStatus> {
    this.clearPoll();
    if (this.elapsedTimer) {
      clearInterval(this.elapsedTimer);
      this.elapsedTimer = null;
    }
    const worker = this.worker;
    this.worker = null;
    this.workerReady = null;
    this.resolveWorkerReady = null;
    if (worker && !worker.isDestroyed()) {
      try {
        worker.webContents.send('capture:worker-command', 'stop');
      } catch {
        // 窗口已销毁时忽略
      }
      worker.destroy();
    }
    this.cleanupTempFiles();
    this.patch({
      state: this.status.state === 'ERROR' ? 'ERROR' : 'IDLE',
      message: reason,
      elapsedMs: 0,
      level: 0
    });
    this.deps.log(`采集已停止：${reason}；残留临时片段=${this.tempFiles.size}`);
    return this.getStatus();
  }

  /** 主动查询一次识别任务状态，供面板刷新 */
  async refreshTask(): Promise<CaptureStatus> {
    const recognitionId = this.status.recognition?.recognitionId;
    if (!recognitionId) {
      return this.getStatus();
    }
    await this.queryTaskOnce(recognitionId);
    return this.getStatus();
  }

  dispose(): void {
    this.clearPoll();
    if (this.elapsedTimer) {
      clearInterval(this.elapsedTimer);
      this.elapsedTimer = null;
    }
    if (this.worker && !this.worker.isDestroyed()) {
      this.worker.destroy();
    }
    this.worker = null;
    this.cleanupTempFiles();
  }

  private isActive(): boolean {
    return (
      this.status.state === 'REQUESTING' ||
      this.status.state === 'CAPTURING' ||
      this.status.state === 'UPLOADING'
    );
  }

  private registerWorkerIpc(): void {
    ipcMain.on('capture:worker-ready', () => {
      this.deps.log('采集工作窗口已就绪');
      this.resolveWorkerReady?.();
      this.resolveWorkerReady = null;
    });

    ipcMain.on('capture:worker-started', (_event: IpcMainEvent, info: { sampleRate?: unknown }) => {
      if (this.status.state !== 'REQUESTING') {
        return;
      }
      const sampleRate = typeof info?.sampleRate === 'number' ? info.sampleRate : CAPTURE_SAMPLE_RATE;
      this.deps.log(`系统音频采集已开始 sampleRate=${sampleRate}`);
      this.patch({
        state: 'CAPTURING',
        message: '正在监听系统声音（可能包含其他应用的声音）',
        error: null
      });
      this.startElapsedTimer();
    });

    ipcMain.on('capture:worker-level', (_event: IpcMainEvent, level: unknown) => {
      if (this.status.state !== 'CAPTURING' || typeof level !== 'number') {
        return;
      }
      this.patch({ level: Math.max(0, Math.min(1, level)), peakLevel: Math.max(this.status.peakLevel, level) });
    });

    ipcMain.on('capture:worker-chunk', (_event: IpcMainEvent, payload: WorkerChunkPayload) => {
      void this.handleChunk(payload);
    });

    ipcMain.on('capture:worker-error', (_event: IpcMainEvent, message: unknown) => {
      const text = typeof message === 'string' ? message : '采集工作窗口报告未知错误';
      this.deps.log(`采集工作窗口错误：${text}`);
      void this.fail('CAPTURE_FAILED', text, true);
    });

    ipcMain.on('capture:worker-ended', () => {
      if (this.isActive()) {
        void this.fail('STREAM_ENDED', '系统音频流已结束（可能是输出设备被移除或权限被收回）', true);
      }
    });
  }

  private async ensureWorker(): Promise<BrowserWindow> {
    if (this.worker && !this.worker.isDestroyed()) {
      await this.workerReady;
      return this.worker;
    }
    const worker = new BrowserWindow({
      show: false,
      width: 480,
      height: 320,
      webPreferences: {
        preload: this.deps.preloadPath,
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
        backgroundThrottling: false,
        partition: CAPTURE_PARTITION
      }
    });
    worker.on('closed', () => {
      if (this.worker === worker) {
        this.worker = null;
        this.workerReady = null;
        this.resolveWorkerReady = null;
      }
    });

    const workerSession = worker.webContents.session;
    workerSession.setDisplayMediaRequestHandler((request, callback) => {
      this.deps.log(
        `display-media 请求 videoRequested=${request.videoRequested} audioRequested=${request.audioRequested} origin=${request.securityOrigin}`
      );
      void (async () => {
        try {
          if (request.videoRequested) {
            const sources = await desktopCapturer.getSources({ types: ['screen'] });
            if (sources.length === 0) {
              this.deps.log('display-media：没有可用的屏幕源');
              callback({});
              return;
            }
            callback({ video: sources[0], audio: 'loopback' });
            return;
          }
          callback({ audio: 'loopback' });
        } catch (error) {
          this.deps.log(
            `display-media 处理器异常：${error instanceof Error ? error.message : String(error)}`
          );
          callback({});
        }
      })();
    });

    this.workerReady = new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => {
        reject(new Error('采集工作窗口就绪超时'));
      }, WORKER_READY_TIMEOUT_MS);
      this.resolveWorkerReady = () => {
        clearTimeout(timer);
        resolve();
      };
    });

    this.worker = worker;
    if (this.deps.isDev) {
      await worker.loadURL(this.deps.pageUrl);
    } else {
      await worker.loadFile(this.deps.pageUrl);
    }
    await this.workerReady;
    return worker;
  }

  private startElapsedTimer(): void {
    if (this.elapsedTimer) {
      clearInterval(this.elapsedTimer);
    }
    const startedAt = Date.now();
    this.elapsedTimer = setInterval(() => {
      this.patch({ elapsedMs: Date.now() - startedAt });
    }, 250);
  }

  private async handleChunk(payload: WorkerChunkPayload): Promise<void> {
    if (this.status.state !== 'CAPTURING' || !payload || !(payload.pcm instanceof ArrayBuffer)) {
      return;
    }
    if (this.elapsedTimer) {
      clearInterval(this.elapsedTimer);
      this.elapsedTimer = null;
    }

    const sampleRate = payload.sampleRate > 0 ? payload.sampleRate : CAPTURE_SAMPLE_RATE;
    const pcm = new Float32Array(payload.pcm);
    const frames = payload.frames;
    const nominal = nominalDurationMs(frames, sampleRate);
    const expected = CAPTURE_DURATION_MS;
    const stats = analyzePcm([pcm]);
    if (pcm.length !== frames) {
      await this.fail(
        'PCM_FRAMES_MISMATCH',
        `PCM 采样点数 ${pcm.length} 与上报值 ${frames} 不一致，已丢弃`,
        true
      );
      return;
    }
    if (Number.isFinite(nominal) && Math.abs(nominal - expected) > 1000) {
      await this.fail('DURATION_MISMATCH', `片段时长 ${nominal} ms 与 10 秒不符，已丢弃`, true);
      return;
    }

    const level = Math.min(1, stats.rms * 8);
    this.deps.log(
      `收到 10 秒片段 frames=${frames} sampleRate=${sampleRate} rms=${stats.rms.toFixed(5)}（上报 ${payload.rms.toFixed(5)}）peak=${stats.peak.toFixed(4)}`
    );

    if (stats.rms < SILENCE_RMS_THRESHOLD) {
      this.deps.log(`能量阈值未通过（rms=${stats.rms.toFixed(6)} < ${SILENCE_RMS_THRESHOLD}），不上传`);
      await this.fail(
        'NO_AUDIO',
        `没有检测到系统声音（RMS=${stats.rms.toFixed(6)}，阈值 ${SILENCE_RMS_THRESHOLD}），未上传片段。请确认系统正在播放声音且未静音。`,
        true
      );
      return;
    }

    const fileName = `system-${new Date().toISOString().replace(/[:.]/g, '-')}.wav`;
    const filePath = join(this.tempDir, fileName);
    const wav = encodeWav([pcm], sampleRate);
    try {
      writeFileSync(filePath, wav);
      this.tempFiles.add(filePath);
    } catch (error) {
      await this.fail(
        'TEMP_WRITE_FAILED',
        `写入临时片段失败：${error instanceof Error ? error.message : String(error)}`,
        true
      );
      return;
    }

    const localDurationMs = probeDurationMs(filePath);
    this.deps.log(
      `临时片段已写入 ${fileName} bytes=${wav.byteLength} 容器时长=${localDurationMs ?? 'N/A'} ms 采样点数=${frames}`
    );
    this.patch({
      state: 'UPLOADING',
      message: '片段已生成，正在上传到本机后端…',
      level,
      peakLevel: Math.max(this.status.peakLevel, level)
    });

    try {
      await this.uploadAndRecognize(filePath, fileName, stats, sampleRate, localDurationMs);
    } finally {
      this.removeTempFile(filePath);
    }
  }

  private async uploadAndRecognize(
    filePath: string,
    fileName: string,
    stats: PcmStats,
    sampleRate: number,
    localDurationMs: number | null
  ): Promise<void> {
    const consentOutcome = await this.deps.clips.createCaptureConsent(1);
    if (!consentOutcome.ok || !consentOutcome.consent) {
      await this.fail(
        'CONSENT_CREATE_FAILED',
        `创建上传授权失败：${consentOutcome.error?.kind ?? 'UNKNOWN'} · ${consentOutcome.error?.message ?? '未知错误'}`,
        true
      );
      return;
    }
    const consentId = consentOutcome.consent.id;
    this.deps.log(`采集片段上传授权已创建 consentId=${consentId}`);

    const upload = await this.deps.clips.uploadClipFile(consentId, filePath);
    if (!upload.ok || !upload.clip) {
      await this.fail(
        upload.endpointMissing ? 'CLIP_ENDPOINT_MISSING' : 'CLIP_UPLOAD_FAILED',
        `片段上传失败：${upload.error?.kind ?? 'UNKNOWN'} · ${upload.error?.message ?? '未知错误'}`,
        true
      );
      return;
    }

    const clip: CaptureClipInfo = {
      clipId: upload.clip.clipId,
      durationMs: upload.clip.durationMs,
      sizeBytes: upload.clip.sizeBytes,
      format: upload.clip.format,
      fileName: upload.clip.fileName || fileName,
      localDurationMs
    };
    const tolerance = 2000;
    if (localDurationMs !== null && Math.abs(upload.clip.durationMs - localDurationMs) > tolerance) {
      this.deps.log(
        `片段时长交叉校验偏差较大：本地=${localDurationMs} ms 服务端=${upload.clip.durationMs} ms`
      );
    }
    this.deps.log(
      `片段上传成功 clipId=${clip.clipId} 服务端时长=${clip.durationMs} ms 本地时长=${localDurationMs ?? 'N/A'} ms 采样率=${sampleRate} rms=${stats.rms.toFixed(5)}`
    );
    this.patch({ clip, message: '片段已上传，正在提交识曲任务…' });

    const submit = await this.deps.recognitions.submit(clip.clipId, consentId);
    if (!submit.ok || !submit.submit) {
      await this.fail(
        'RECOGNITION_SUBMIT_FAILED',
        `提交识曲失败：${submit.error?.kind ?? 'UNKNOWN'} · ${submit.error?.message ?? '未知错误'}`,
        true,
        clip
      );
      return;
    }

    this.deps.log(`识曲任务已提交 recognitionId=${submit.submit.recognitionId}`);
    // DONE 仅表示「片段已上传并提交」，识别结论要等轮询到终态
    this.patch({
      state: 'DONE',
      message: '10 秒片段已上传并提交识曲任务，等待识别结果…',
      recognition: {
        recognitionId: submit.submit.recognitionId,
        status: submit.submit.status,
        providerId: null,
        errorCode: null,
        errorMessage: null,
        mockProvider: false,
        candidates: []
      }
    });
    this.startPolling(submit.submit.recognitionId);
    await this.stopWorkerAfterChunk();
  }

  private startPolling(recognitionId: string): void {
    this.clearPoll();
    this.pollStartedAt = Date.now();
    this.pollIntervalMs = POLL_START_INTERVAL_MS;
    this.schedulePoll(recognitionId);
  }

  /** 退避轮询：下一次查询间隔 1 秒起步、翻倍封顶 3 秒，到达 90 秒 deadline 即停止 */
  private schedulePoll(recognitionId: string): void {
    this.pollTimer = setTimeout(() => {
      this.pollTimer = null;
      void (async () => {
        await this.queryTaskOnce(recognitionId);
        if (this.isRecognitionTerminal()) {
          this.clearPoll();
          return;
        }
        const elapsed = Date.now() - this.pollStartedAt;
        if (isPollDeadlineReached(elapsed)) {
          this.deps.log(
            `识别轮询到达 deadline ${POLL_DEADLINE_MS}ms，停止轮询并保留任务 ${recognitionId} 供手动查询`
          );
          this.patch({
            state: 'TIMEOUT',
            message: `识别超时（已等待 ${Math.round(POLL_DEADLINE_MS / 1000)} 秒），可凭任务 ID 继续查询`
          });
          this.clearPoll();
          return;
        }
        this.pollIntervalMs = nextPollIntervalMs(this.pollIntervalMs);
        this.schedulePoll(recognitionId);
      })();
    }, this.pollIntervalMs);
  }

  private isRecognitionTerminal(): boolean {
    const status = this.status.recognition?.status;
    return status === 'SUCCEEDED' || status === 'NO_MATCH' || status === 'FAILED' || status === 'CANCELLED';
  }

  private async queryTaskOnce(recognitionId: string): Promise<void> {
    const outcome = await this.deps.recognitions.get(recognitionId);
    if (!outcome.ok || !outcome.task) {
      this.deps.log(
        `识曲任务查询失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
      );
      return;
    }
    const task = outcome.task;
    const outcomeLabel = describeRecognitionOutcome(task.status, task.providerId);
    const nextState = captureStateForRecognition(task.status);
    const terminal = nextState !== 'RECOGNIZING';
    // 已超时后手动刷新仍保持 TIMEOUT 提示，避免把「仍在跑」显示成识别完成
    const keepTimeout = !terminal && this.status.state === 'TIMEOUT';
    const candidates = task.candidates.map((candidate) => ({
      title: candidate.title,
      artists: candidate.artists,
      album: candidate.album,
      confidence: candidate.confidence,
      mock: outcomeLabel.mockProvider
    }));
    this.patch({
      recognition: {
        recognitionId: task.recognitionId,
        status: task.status,
        providerId: task.providerId,
        errorCode: task.error?.code ?? null,
        errorMessage: task.error?.message ?? null,
        mockProvider: outcomeLabel.mockProvider,
        candidates
      },
      state: terminal ? nextState : keepTimeout ? 'TIMEOUT' : 'RECOGNIZING',
      message: terminal
        ? outcomeLabel.message
        : keepTimeout
          ? this.status.message
          : '识别中，正在等待后端返回结果…'
    });
    this.deps.log(
      `识曲任务状态 ${task.status} providerId=${task.providerId ?? 'N/A'} candidates=${candidates.length} error=${task.error?.code ?? 'N/A'} mock=${outcomeLabel.mockProvider}`
    );
    if (outcomeLabel.mockProvider) {
      this.deps.log('识曲结果来自 Mock Provider：未配置识别密钥，不作为真实识别结论');
    }
  }

  private async stopWorkerAfterChunk(): Promise<void> {
    const worker = this.worker;
    this.worker = null;
    this.workerReady = null;
    this.resolveWorkerReady = null;
    if (worker && !worker.isDestroyed()) {
      try {
        worker.webContents.send('capture:worker-command', 'stop');
      } catch {
        // 忽略
      }
      worker.destroy();
    }
    this.deps.log('采集工作窗口已销毁（片段处理完成）');
  }

  private async fail(
    kind: string,
    message: string,
    stopWorker: boolean,
    clip: CaptureClipInfo | null = this.status.clip
  ): Promise<CaptureStatus> {
    this.deps.log(`采集失败 kind=${kind} message=${message}`);
    this.clearPoll();
    if (this.elapsedTimer) {
      clearInterval(this.elapsedTimer);
      this.elapsedTimer = null;
    }
    if (stopWorker) {
      await this.stopWorkerAfterChunk();
      this.cleanupTempFiles();
    }
    this.patch({
      state: 'ERROR',
      error: { kind, message },
      message: `采集失败：${message}`,
      elapsedMs: 0,
      level: 0,
      clip
    });
    return this.getStatus();
  }

  private clearPoll(): void {
    if (this.pollTimer) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }

  private removeTempFile(filePath: string): void {
    if (!this.tempFiles.has(filePath)) {
      return;
    }
    try {
      rmSync(filePath, { force: true });
      this.tempFiles.delete(filePath);
      this.deps.log(`临时片段已删除 ${filePath}`);
    } catch (error) {
      this.deps.log(
        `临时片段删除失败 ${filePath}：${error instanceof Error ? error.message : String(error)}`
      );
    }
    this.patch({ tempFilesRemaining: this.tempFiles.size });
  }

  private cleanupTempFiles(): void {
    for (const filePath of Array.from(this.tempFiles)) {
      this.removeTempFile(filePath);
    }
    // 兜底：清理历史遗留片段，避免临时目录无限增长
    try {
      const leftovers = readdirSync(this.tempDir)
        .filter((name) => name.endsWith('.wav'))
        .sort();
      while (leftovers.length > MAX_TEMP_FILES) {
        const oldest = leftovers.shift();
        if (oldest) {
          rmSync(join(this.tempDir, oldest), { force: true });
        }
      }
    } catch {
      // 临时目录不存在时忽略
    }
    this.patch({ tempFilesRemaining: this.tempFiles.size });
  }

  private patch(patch: Partial<CaptureStatus>): void {
    this.status = {
      ...this.status,
      ...patch,
      consentGranted: this.deps.consent.get().granted,
      updatedAt: new Date().toISOString()
    };
    this.deps.broadcast(this.getStatus());
  }
}

/** 供上层直接计算 RMS 的导出，便于测试与诊断 */
export { analyzePcm, encodeWav };
