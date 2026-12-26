import { BrowserWindow, dialog, shell } from 'electron';
import { accessSync, constants, existsSync, mkdirSync, readdirSync, statSync, unlinkSync } from 'node:fs';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import { randomUUID } from 'node:crypto';
import {
  checkLocalRecord,
  inspectDownloadedFile,
  isAudioFormatName,
  isUuid,
  prepareDownloadDirectory,
  validateDownloadDirectory,
  type LocalFileRecord,
  type LocalFileView,
  type LocalMusicSettings
} from './local-music-policy';
import { LocalMusicStore } from './local-music-store';
import { readLocalAudioMetadata } from './audio-metadata';

export interface LocalMusicOutcome {
  ok: boolean;
  error: string | null;
  errorCode?: string | null;
  retryable?: boolean;
}

export interface LocalFileOutcome extends LocalMusicOutcome {
  file: LocalFileView | null;
}

export interface LocalFileListOutcome extends LocalMusicOutcome {
  files: LocalFileView[];
}

export interface LocalMusicSettingsOutcome extends LocalMusicOutcome {
  settings: LocalMusicSettings | null;
  canceled: boolean;
}

export interface LocalImportMetadata {
  title: string;
  artists: string[];
  album: string | null;
  durationMs: number | null;
}

export interface LocalImportLibraryResult {
  ok: boolean;
  recordingId?: string | null;
  error?: string | null;
}

export type LocalImportLibraryCreator = (
  metadata: LocalImportMetadata
) => Promise<LocalImportLibraryResult>;

export interface LocalImportOutcome extends LocalMusicOutcome {
  file: LocalFileView | null;
  recordingId: string | null;
  created: boolean;
}

/**
 * 本地音乐文件管理：目录选择、已有文件导入、存在性检查、打开目录、
 * 移除关联与删除实际文件（两者明确区分，删除需显式参数）。
 */
export class LocalMusicService {
  constructor(
    private readonly store: LocalMusicStore,
    private readonly defaultDirectory: string,
    private readonly log: (message: string) => void
  ) {}

  getSettings(): LocalMusicSettings {
    const configured = this.store.getDownloadDirectory();
    return {
      downloadDirectory: configured ?? this.defaultDirectory,
      defaultDirectory: this.defaultDirectory,
      configured: configured !== null
    };
  }

  updateDirectory(raw: unknown): LocalMusicSettingsOutcome {
    try {
      const directory = validateDownloadDirectory(raw);
      mkdirSync(directory, { recursive: true });
      accessSync(directory, constants.W_OK);
      this.store.setDownloadDirectory(directory);
      this.log(`本地音乐保存目录已更新为 ${directory}`);
      return { ok: true, settings: this.getSettings(), canceled: false, error: null };
    } catch (error) {
      return {
        ok: false,
        settings: this.getSettings(),
        canceled: false,
        errorCode: 'LOCAL_MUSIC_DIRECTORY_INVALID',
        retryable: false,
        error: `保存目录不可用：${error instanceof Error ? error.message : String(error)}`
      };
    }
  }

  async chooseDirectory(window: BrowserWindow | null): Promise<LocalMusicSettingsOutcome> {
    const current = this.getSettings();
    const options: Electron.OpenDialogOptions = {
      title: '选择本地音乐保存目录',
      defaultPath: current.downloadDirectory,
      properties: ['openDirectory', 'createDirectory']
    };
    const result = window
      ? await dialog.showOpenDialog(window, options)
      : await dialog.showOpenDialog(options);
    if (result.canceled || result.filePaths.length === 0) {
      return { ok: false, settings: current, canceled: true, error: null };
    }
    return this.updateDirectory(result.filePaths[0]);
  }

  ensureDownloadDirectory(): string {
    const directory = validateDownloadDirectory(this.getSettings().downloadDirectory);
    prepareDownloadDirectory(directory);
    accessSync(directory, constants.W_OK);
    return directory;
  }

  listFiles(recordingId?: string | null): LocalFileListOutcome {
    if (recordingId && !isUuid(recordingId)) {
      return { ok: false, files: [], error: 'recordingId 不是合法 UUID' };
    }
    const files = this.store.listFiles(recordingId ?? null).map(checkLocalRecord);
    return { ok: true, files, error: null };
  }

  /** 选择本地音频文件并作为新歌曲导入曲库：读取标签元数据 → 后端创建曲库记录 → 本机登记路径 */
  async importNew(window: BrowserWindow | null,
                   createLibraryRecording: LocalImportLibraryCreator): Promise<LocalImportOutcome> {
    const options: Electron.OpenDialogOptions = {
      title: '导入本地音乐到曲库',
      properties: ['openFile'],
      filters: [
        { name: '音频文件', extensions: ['mp3', 'm4a', 'wav', 'flac', 'ogg'] },
        { name: '所有文件', extensions: ['*'] }
      ]
    };
    const result = window
      ? await dialog.showOpenDialog(window, options)
      : await dialog.showOpenDialog(options);
    if (result.canceled || result.filePaths.length === 0) {
      return { ok: false, file: null, recordingId: null, created: false, error: null };
    }
    return this.registerNewFile(result.filePaths[0], createLibraryRecording);
  }

  /**
   * 校验本地音频文件并从标签读取标题/艺人/专辑/时长，交由调用方写入曲库后登记本机索引。
   * 同一路径已存在本机索引时直接返回原关联，不重复创建曲库记录。
   */
  async registerNewFile(rawFilePath: string,
                        createLibraryRecording: LocalImportLibraryCreator): Promise<LocalImportOutcome> {
    const invalid = (error: string, errorCode = 'LOCAL_FILE_INVALID'): LocalImportOutcome => ({
      ok: false, file: null, recordingId: null, created: false, error, errorCode, retryable: false
    });
    if (typeof rawFilePath !== 'string' || !rawFilePath.trim() || !isAbsolute(rawFilePath)) {
      return invalid('本地文件路径必须是绝对路径');
    }
    if (rawFilePath.includes('\0')) {
      return invalid('本地文件路径非法');
    }
    const filePath = resolve(rawFilePath);
    try {
      const stat = statSync(filePath);
      if (!stat.isFile()) {
        return invalid('所选路径不是普通文件');
      }
    } catch {
      return invalid('所选文件不存在或无法读取');
    }
    const inspected = inspectDownloadedFile(filePath);
    if (!inspected.valid || !inspected.format) {
      return invalid(`本地文件校验失败：${inspected.reasons.join('；')}`);
    }
    const existing = this.store.findFileByPathAny(filePath);
    if (existing) {
      return { ok: true, file: checkLocalRecord(existing), recordingId: existing.recordingId,
        created: false, error: null };
    }

    const metadata = await readLocalAudioMetadata(filePath);
    const durationMs = normalizeDurationMs(inspected.durationMs ?? metadata.durationMs);
    let created: LocalImportLibraryResult;
    try {
      created = await createLibraryRecording({
        title: metadata.title,
        artists: metadata.artists,
        album: metadata.album,
        durationMs
      });
    } catch (error) {
      return {
        ok: false, file: null, recordingId: null, created: false,
        errorCode: 'LOCAL_IMPORT_FAILED', retryable: true,
        error: `写入曲库失败：${error instanceof Error ? error.message : String(error)}`
      };
    }
    if (!created.ok || !isUuid(created.recordingId)) {
      return {
        ok: false, file: null, recordingId: null, created: false,
        errorCode: 'LOCAL_IMPORT_FAILED', retryable: true,
        error: `写入曲库失败：${created.error || '曲库未返回合法 recordingId'}`
      };
    }
    const record: LocalFileRecord = {
      id: randomUUID(),
      recordingId: created.recordingId,
      title: metadata.title,
      artists: metadata.artists,
      fileName: basename(filePath),
      filePath,
      format: inspected.format,
      sizeBytes: inspected.sizeBytes,
      durationMs,
      sourceProvider: 'LOCAL_FILE',
      license: 'USER_PROVIDED',
      licenseUrl: null,
      pageUrl: null,
      taskId: null,
      addedAt: new Date().toISOString(),
      managed: false
    };
    try {
      const saved = this.store.addFile(record);
      this.log(`已导入本地音乐并加入曲库 recordingId=${saved.recordingId} format=${saved.format} size=${saved.sizeBytes}`);
      return { ok: true, file: checkLocalRecord(saved), recordingId: saved.recordingId,
        created: true, error: null };
    } catch (error) {
      return {
        ok: false, file: null, recordingId: created.recordingId, created: true,
        errorCode: 'LOCAL_SAVE_FAILED', retryable: true,
        error: `已写入曲库但保存本地索引失败：${error instanceof Error ? error.message : String(error)}`
      };
    }
  }

  async importExisting(window: BrowserWindow | null, recordingId: string, title: string,
                        artists: string[]): Promise<LocalFileOutcome> {
    if (!isUuid(recordingId)) {
      return { ok: false, file: null, error: 'recordingId 不是合法 UUID' };
    }
    const options: Electron.OpenDialogOptions = {
      title: '选择已有本地音乐文件',
      properties: ['openFile'],
      filters: [
        { name: '音频文件', extensions: ['mp3', 'm4a', 'wav', 'flac', 'ogg'] },
        { name: '所有文件', extensions: ['*'] }
      ]
    };
    const result = window
      ? await dialog.showOpenDialog(window, options)
      : await dialog.showOpenDialog(options);
    if (result.canceled || result.filePaths.length === 0) {
      return { ok: false, file: null, error: null };
    }
    return this.registerExistingFile(recordingId, title, artists, result.filePaths[0]);
  }

  /** 校验并关联用户已有文件：不复制、不修改原文件，仅在本机索引登记 */
  registerExistingFile(recordingId: string, title: string, artists: string[],
                       rawFilePath: string): LocalFileOutcome {
    if (!isUuid(recordingId)) {
      return { ok: false, file: null, error: 'recordingId 不是合法 UUID' };
    }
    if (typeof rawFilePath !== 'string' || !rawFilePath.trim() || !isAbsolute(rawFilePath)) {
      return { ok: false, file: null, error: '本地文件路径必须是绝对路径' };
    }
    if (rawFilePath.includes('\0')) {
      return { ok: false, file: null, error: '本地文件路径非法' };
    }
    const filePath = resolve(rawFilePath);
    try {
      const stat = statSync(filePath);
      if (!stat.isFile()) {
        return { ok: false, file: null, error: '所选路径不是普通文件' };
      }
    } catch {
      return { ok: false, file: null, error: '所选文件不存在或无法读取', errorCode: 'LOCAL_FILE_INVALID', retryable: false };
    }
    const inspected = inspectDownloadedFile(filePath);
    if (!inspected.valid || !inspected.format) {
      return {
        ok: false,
        file: null,
        error: `本地文件校验失败：${inspected.reasons.join('；')}`,
        errorCode: 'LOCAL_FILE_INVALID',
        retryable: false
      };
    }
    const existing = this.store.findFileByPath(recordingId, filePath);
    if (existing) {
      return { ok: true, file: checkLocalRecord(existing), error: null };
    }
    const record: LocalFileRecord = {
      id: randomUUID(),
      recordingId,
      title: title && title.trim() ? title.trim() : inspected.format,
      artists: Array.isArray(artists) ? artists.filter((item) => typeof item === 'string') : [],
      fileName: basename(filePath),
      filePath,
      format: inspected.format,
      sizeBytes: inspected.sizeBytes,
      durationMs: inspected.durationMs,
      sourceProvider: 'LOCAL_FILE',
      license: 'USER_PROVIDED',
      licenseUrl: null,
      pageUrl: null,
      taskId: null,
      addedAt: new Date().toISOString(),
      managed: false
    };
    try {
      const saved = this.store.addFile(record);
      this.log(`已关联本地文件 recordingId=${recordingId} format=${saved.format} size=${saved.sizeBytes}`);
      return { ok: true, file: checkLocalRecord(saved), error: null };
    } catch (error) {
      return {
        ok: false,
        file: null,
        error: `保存本地文件索引失败：${error instanceof Error ? error.message : String(error)}`,
        errorCode: 'LOCAL_SAVE_FAILED',
        retryable: true
      };
    }
  }

  openContainingFolder(fileId: string): LocalMusicOutcome {
    const record = this.store.findFile(fileId);
    if (!record) {
      return { ok: false, error: '本地文件关联不存在', errorCode: 'LOCAL_FILE_NOT_FOUND', retryable: false };
    }
    if (existsSync(record.filePath)) {
      shell.showItemInFolder(record.filePath);
      return { ok: true, error: null };
    }
    const parent = dirname(record.filePath);
    if (existsSync(parent)) {
      void shell.openPath(parent);
      return { ok: true, error: null };
    }
    return {
      ok: false, error: '文件及其所在目录均不存在，文件可能已被移动或删除',
      errorCode: 'LOCAL_FILE_NOT_FOUND', retryable: false
    };
  }

  /**
   * 移除本地文件关联；deletePhysicalFile=true 时同时删除索引登记的文件。
   * 无论哪种方式都不删除后端曲库歌曲、收藏或歌单关系。
   */
  removeFile(fileId: string, deletePhysicalFile: boolean): LocalMusicOutcome & { deletedFile: boolean } {
    const record = this.store.findFile(fileId);
    if (!record) {
      return { ok: false, deletedFile: false, error: '本地文件关联不存在' };
    }
    let deletedFile = false;
    if (deletePhysicalFile) {
      try {
        if (existsSync(record.filePath)) {
          const stat = statSync(record.filePath);
          if (!stat.isFile()) {
            return { ok: false, deletedFile: false, error: '目标路径不是普通文件，拒绝删除' };
          }
          unlinkSync(record.filePath);
          deletedFile = true;
        }
      } catch (error) {
        return {
          ok: false,
          deletedFile: false,
          error: `删除文件失败：${error instanceof Error ? error.message : String(error)}`
        };
      }
    }
    try {
      this.store.removeFile(fileId);
    } catch (error) {
      return {
        ok: false,
        deletedFile,
        error: `更新本地文件索引失败：${error instanceof Error ? error.message : String(error)}`
      };
    }
    this.log(
      `本地文件关联已移除 fileId=${fileId} deletePhysicalFile=${deletePhysicalFile} deleted=${deletedFile}`
    );
    return { ok: true, deletedFile, error: null };
  }

  /** 启动时清理上次异常退出遗留的下载临时文件，不触碰最终保存文件 */
  cleanupStaleParts(): number {
    const directory = this.getSettings().downloadDirectory;
    if (!directory || !existsSync(directory)) {
      return 0;
    }
    let removed = 0;
    try {
      for (const name of readdirSync(directory)) {
        if (!name.startsWith('.musicbridge-') || !name.endsWith('.part')) {
          continue;
        }
        try {
          unlinkSync(join(directory, name));
          removed += 1;
        } catch {
          // 忽略单个临时文件清理失败
        }
      }
    } catch {
      return removed;
    }
    if (removed > 0) {
      this.log(`已清理 ${removed} 个遗留下载临时文件`);
    }
    return removed;
  }

  isSupportedFormat(format: string): boolean {
    return isAudioFormatName(format);
  }
}

function normalizeDurationMs(value: number | null | undefined): number | null {
  if (typeof value !== 'number' || !Number.isFinite(value) || value <= 0) {
    return null;
  }
  const rounded = Math.round(value);
  return rounded > 24 * 60 * 60 * 1000 ? null : rounded;
}
