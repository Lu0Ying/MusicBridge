import { existsSync, mkdirSync, unlinkSync } from 'node:fs';
import { open, type FileHandle } from 'node:fs/promises';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { ConfigStore } from './config';
import type { AuthManager } from './auth';
import type { RecognitionClient } from './recognitions';
import { LocalMusicService } from './local-music';
import { LocalMusicStore } from './local-music-store';
import {
  checkLocalRecord,
  copyFileExclusive,
  inspectDownloadedFile,
  isUuid,
  normalizeAudioFormat,
  resolveSafeTargetPath,
  type DownloadTaskView,
  type DownloadUpdateEvent,
  type LocalFileRecord
} from './local-music-policy';

const MAX_LOCAL_DOWNLOAD_BYTES = 1024 * 1024 * 1024;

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

export interface DownloadManagerDeps {
  store: ConfigStore;
  auth: AuthManager;
  client: RecognitionClient;
  localMusic: LocalMusicService;
  localStore: LocalMusicStore;
  log: (message: string) => void;
  onUpdate: (event: DownloadUpdateEvent) => void;
  fetchImpl?: typeof fetch;
}

interface ActiveJob {
  controller: AbortController;
  task: DownloadTaskView;
  tempPath: string | null;
}

interface DownloadMeta {
  title: string;
  artists: string[];
}

/**
 * 下载任务主进程协调器：
 * 后端负责来源校验、任务状态与受控字节流转发；主进程负责本地目录、流式落盘、
 * 校验、安全命名、原子落位与本地文件关联。Renderer 只收到进度事件和投影视图。
 */
export class DownloadManager {
  private readonly activeJobs = new Map<string, ActiveJob>();
  private readonly activeKeys = new Map<string, string>();

  constructor(private readonly deps: DownloadManagerDeps) {}

  async start(recordingId: string, sourceId: string, title: string, artists: string[]): Promise<DownloadStartOutcome> {
    if (!isUuid(recordingId)) {
      return this.startFail('recordingId 不是合法 UUID', false);
    }
    if (typeof sourceId !== 'string' || !sourceId.trim() || sourceId.length > 128) {
      return this.startFail('sourceId 非法', false);
    }
    const key = `${recordingId}:${sourceId.trim()}`;
    const activeTaskId = this.activeKeys.get(key);
    if (activeTaskId) {
      const active = this.activeJobs.get(activeTaskId);
      if (active) {
        return { ok: true, task: active.task, started: false, error: null, unauthorized: false };
      }
      this.activeKeys.delete(key);
    }
    const outcome = await this.deps.client.createDownloadTask(recordingId, sourceId.trim());
    if (!outcome.ok || !outcome.task) {
      return this.startFail(
        `${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '创建下载任务失败'}`,
        outcome.unauthorized
      );
    }
    const task = outcome.task;
    if (task.status !== 'READY') {
      if (task.status === 'COMPLETED' || task.status === 'FAILED' || task.status === 'CANCELLED') {
        return {
          ok: true, task, started: false,
          error: task.status === 'FAILED'
            ? (task.errorMessage || task.errorCode || '任务已失败') : null,
          unauthorized: false
        };
      }
      const existing = this.activeJobs.get(task.taskId);
      return { ok: true, task: existing?.task ?? task, started: false, error: null, unauthorized: false };
    }
    if (this.activeJobs.has(task.taskId)) {
      return { ok: true, task: this.activeJobs.get(task.taskId)!.task, started: false, error: null, unauthorized: false };
    }
    const controller = new AbortController();
    const active: ActiveJob = { controller, task, tempPath: null };
    this.activeJobs.set(task.taskId, active);
    this.activeKeys.set(key, task.taskId);
    this.emit({ task, phase: 'READY', localFile: null, error: null });
    const meta: DownloadMeta = {
      title: typeof title === 'string' ? title : '',
      artists: Array.isArray(artists) ? artists.filter((item): item is string => typeof item === 'string') : []
    };
    void this.runJob(task, meta, active);
    return { ok: true, task, started: true, error: null, unauthorized: false };
  }

  async cancel(taskId: string): Promise<DownloadCancelOutcome> {
    if (!isUuid(taskId)) {
      return { ok: false, task: null, error: 'taskId 不是合法 UUID', unauthorized: false };
    }
    const outcome = await this.deps.client.cancelDownloadTask(taskId);
    if (!outcome.ok || !outcome.task) {
      return {
        ok: false,
        task: null,
        error: `${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '取消任务失败'}`,
        unauthorized: outcome.unauthorized
      };
    }
    const active = this.activeJobs.get(taskId);
    if (active) {
      active.controller.abort();
    }
    this.emit({ task: outcome.task, phase: 'CANCELLED', localFile: null, error: null });
    return { ok: true, task: outcome.task, error: null, unauthorized: false };
  }

  /** 应用退出时中止所有进行中的下载并尽力清理临时文件，返回被中止的任务数 */
  shutdown(reason = '应用退出'): number {
    let aborted = 0;
    for (const [taskId, active] of this.activeJobs) {
      aborted += 1;
      try {
        active.controller.abort();
      } catch {
        // 中止异常不影响退出流程
      }
      this.cleanupTemp(active.tempPath);
      this.deps.log(`下载任务已中止 taskId=${taskId} reason=${reason}`);
    }
    this.activeJobs.clear();
    this.activeKeys.clear();
    return aborted;
  }

  async list(page = 0, size = 20) {
    return this.deps.client.listDownloadTasks(page, size);
  }

  async get(taskId: string) {
    return this.deps.client.getDownloadTask(taskId);
  }

  private async runJob(task: DownloadTaskView, meta: DownloadMeta, active: ActiveJob): Promise<void> {
    let tempPath: string | null = null;
    try {
      const token = this.deps.auth.getAccessToken();
      if (!token) {
        throw new Error('请先登录后再下载');
      }
      if (!normalizeAudioFormat(task.format)) {
        throw new Error('下载格式不受支持');
      }
      const root = this.deps.localMusic.ensureDownloadDirectory();
      const target = resolveSafeTargetPath(root, meta.title, meta.artists, task.format, existsSync);
      tempPath = join(root, `.musicbridge-${task.taskId}-${Date.now()}.part`);
      active.tempPath = tempPath;
      const config = this.deps.store.get();
      const fetchImpl = this.deps.fetchImpl ?? globalThis.fetch.bind(globalThis);
      const response = await fetchImpl(`${config.apiBaseUrl}/api/v1/downloads/${task.taskId}/content`, {
        method: 'GET',
        signal: active.controller.signal,
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: '*/*'
        }
      });
      if (response.status === 401) {
        this.deps.auth.invalidateSession('登录已失效，请重新登录');
        throw new Error('登录已失效，请重新登录');
      }
      if (!response.ok) {
        const text = await response.text().catch(() => '');
        const parsed = parseJson(text);
        const code = typeof parsed?.code === 'string' ? parsed.code : `HTTP_${response.status}`;
        const message = typeof parsed?.message === 'string' ? parsed.message : '下载来源请求失败';
        throw new Error(`${code} · ${message}`);
      }
      const headerLength = Number(response.headers.get('content-length') ?? '');
      const totalBytes = Number.isFinite(headerLength) && headerLength > 0
        ? headerLength
        : (task.totalBytes ?? task.expectedSizeBytes ?? null);
      const handle = await open(tempPath, 'wx');
      let bytes = 0;
      let lastEmit = 0;
      try {
        const body = response.body as unknown as AsyncIterable<Uint8Array> | null;
        if (!body) {
          throw new Error('下载响应为空');
        }
        for await (const chunk of body) {
          if (active.controller.signal.aborted) {
            const error = new Error('下载已取消');
            error.name = 'AbortError';
            throw error;
          }
          const buffer = Buffer.from(chunk);
          await writeAll(handle, buffer);
          bytes += buffer.length;
          if (bytes > MAX_LOCAL_DOWNLOAD_BYTES) {
            throw new Error('下载文件超过本地允许大小上限');
          }
          if (totalBytes !== null && bytes > totalBytes) {
            throw new Error('下载字节数超过预期大小');
          }
          const now = Date.now();
          if (now - lastEmit >= 100) {
            lastEmit = now;
            this.emit({
              task: { ...task, status: 'RUNNING', bytesDownloaded: bytes, totalBytes },
              phase: 'RUNNING', localFile: null, error: null
            });
          }
        }
        await handle.sync();
      } finally {
        await handle.close().catch(() => undefined);
      }
      if (bytes <= 0) {
        throw new Error('下载内容为空');
      }
      if (totalBytes !== null && bytes !== totalBytes) {
        throw new Error(`下载不完整（预期 ${totalBytes} 字节，实际 ${bytes} 字节）`);
      }
      const inspected = inspectDownloadedFile(tempPath, {
        expectedFormat: task.format,
        expectedSizeBytes: totalBytes
      });
      if (!inspected.valid || !inspected.format) {
        throw new Error(`文件校验失败：${inspected.reasons.join('；')}`);
      }
      mkdirSync(target.directoryPath, { recursive: true });
      copyFileExclusive(tempPath, target.targetPath);
      const finalSize = inspected.sizeBytes;
      try {
        unlinkSync(tempPath);
      } catch {
        // 临时文件清理失败不影响已保存文件
      }
      tempPath = null;
      const record: LocalFileRecord = {
        id: randomUUID(),
        recordingId: task.recordingId,
        title: meta.title.trim() || task.fileName,
        artists: meta.artists,
        fileName: target.targetPath.split(/[\\/]/).pop() ?? task.fileName,
        filePath: target.targetPath,
        format: inspected.format,
        sizeBytes: finalSize,
        durationMs: inspected.durationMs,
        sourceProvider: task.providerId,
        license: task.license,
        licenseUrl: task.licenseUrl,
        pageUrl: task.pageUrl,
        taskId: task.taskId,
        addedAt: new Date().toISOString(),
        managed: true
      };
      const saved = this.deps.localStore.addFile(record);
      this.deps.log(
        `下载完成 taskId=${task.taskId} format=${saved.format} size=${saved.sizeBytes} file=${saved.fileName}`
      );
      this.emit({
        task: { ...task, status: 'COMPLETED', bytesDownloaded: bytes, totalBytes },
        phase: 'SAVED', localFile: checkLocalRecord(saved), error: null
      });
    } catch (error) {
      const aborted = active.controller.signal.aborted
        || (error instanceof Error && error.name === 'AbortError');
      this.cleanupTemp(tempPath ?? active.tempPath);
      if (aborted) {
        this.emit({
          task: { ...task, status: 'CANCELLED' }, phase: 'CANCELLED', localFile: null, error: null
        });
      } else {
        const message = error instanceof Error ? error.message : String(error);
        this.deps.log(`下载失败 taskId=${task.taskId} message=${message}`);
        const failure = classifyLocalSaveFailure(message);
        await this.deps.client.reportDownloadFailure(task.taskId, failure.code, message)
          .catch(() => undefined);
        this.emit({
          task: { ...task, status: 'FAILED', errorCode: failure.code, errorMessage: message },
          phase: 'FAILED', localFile: null, error: message
        });
      }
    } finally {
      this.cleanupTemp(tempPath ?? active.tempPath);
      this.activeJobs.delete(task.taskId);
      for (const [key, value] of this.activeKeys.entries()) {
        if (value === task.taskId) {
          this.activeKeys.delete(key);
        }
      }
    }
  }

  private cleanupTemp(path: string | null): void {
    if (!path) {
      return;
    }
    try {
      if (existsSync(path)) {
        unlinkSync(path);
      }
    } catch (error) {
      this.deps.log(`清理临时文件失败 ${error instanceof Error ? error.message : String(error)}`);
    }
  }

  private emit(event: DownloadUpdateEvent): void {
    try {
      this.deps.onUpdate(event);
    } catch {
      // 渲染进程关闭或事件回调异常不影响主进程任务
    }
  }

  private startFail(error: string, unauthorized: boolean): DownloadStartOutcome {
    return { ok: false, task: null, started: false, error, unauthorized };
  }
}

async function writeAll(handle: FileHandle, buffer: Buffer): Promise<void> {
  let offset = 0;
  while (offset < buffer.length) {
    const { bytesWritten } = await handle.write(buffer, offset, buffer.length - offset);
    if (bytesWritten <= 0) {
      throw new Error('写入本地临时文件失败');
    }
    offset += bytesWritten;
  }
}

function classifyLocalSaveFailure(message: string): { code: string; retryable: boolean } {
  if (message.includes('保存目录') || message.includes('根目录') || message.includes('绝对路径')) {
    return { code: 'LOCAL_MUSIC_DIRECTORY_INVALID', retryable: false };
  }
  if (message.includes('同名') || message.includes('EEXIST')) {
    return { code: 'LOCAL_FILE_NAME_CONFLICT', retryable: false };
  }
  if (message.includes('EACCES') || message.includes('ENOSPC') || message.includes('EROFS')
      || message.includes('EPERM') || message.includes('写入') || message.includes('磁盘')
      || message.includes('权限')) {
    return { code: 'LOCAL_FILE_WRITE_FAILED', retryable: true };
  }
  if (message.includes('校验失败') || message.includes('HTML') || message.includes('格式')
      || message.includes('文件头') || message.includes('文件为空')) {
    return { code: 'LOCAL_FILE_INVALID', retryable: false };
  }
  return { code: 'LOCAL_SAVE_FAILED', retryable: true };
}

function parseJson(text: string): Record<string, unknown> | null {
  try {
    const value = JSON.parse(text);
    return typeof value === 'object' && value !== null ? value as Record<string, unknown> : null;
  } catch {
    return null;
  }
}
