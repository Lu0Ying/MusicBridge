import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import {
  isUuid,
  validateDownloadDirectory,
  writeJsonAtomic,
  type LocalAudioFormat,
  type LocalFileRecord
} from './local-music-policy';

interface StoredState {
  version: 1;
  downloadDirectory: string | null;
  files: LocalFileRecord[];
}

/**
 * Electron 本地音乐索引：保存目录偏好与本地文件关联。
 * 路径只存在本机 userData 中，不上传后端数据库；写入使用临时文件 + rename 原子替换。
 */
export class LocalMusicStore {
  private readonly filePath: string;

  constructor(userDataDir: string, fileName = 'local-music.json') {
    this.filePath = join(userDataDir, fileName);
  }

  getFilePath(): string {
    return this.filePath;
  }

  getDownloadDirectory(): string | null {
    return this.read().downloadDirectory;
  }

  setDownloadDirectory(raw: string): string {
    const directory = validateDownloadDirectory(raw);
    mkdirSync(directory, { recursive: true });
    const state = this.read();
    state.downloadDirectory = directory;
    this.write(state);
    return directory;
  }

  listFiles(recordingId?: string | null): LocalFileRecord[] {
    const files = this.read().files;
    return recordingId ? files.filter((item) => item.recordingId === recordingId) : files;
  }

  findFile(fileId: string): LocalFileRecord | null {
    return this.read().files.find((item) => item.id === fileId) ?? null;
  }

  findFileByPath(recordingId: string, filePath: string): LocalFileRecord | null {
    return this.read().files.find((item) =>
      item.recordingId === recordingId && item.filePath === filePath) ?? null;
  }

  /** 按路径查找本机已有索引（不区分 recordingId），用于本地导入去重 */
  findFileByPathAny(filePath: string): LocalFileRecord | null {
    return this.read().files.find((item) => item.filePath === filePath) ?? null;
  }

  addFile(record: LocalFileRecord): LocalFileRecord {
    const state = this.read();
    const existingByPath = state.files.find((item) =>
      item.recordingId === record.recordingId && item.filePath === record.filePath);
    if (existingByPath) {
      return existingByPath;
    }
    state.files.push(record);
    this.write(state);
    return record;
  }

  removeFile(fileId: string): LocalFileRecord | null {
    const state = this.read();
    const index = state.files.findIndex((item) => item.id === fileId);
    if (index < 0) {
      return null;
    }
    const [removed] = state.files.splice(index, 1);
    this.write(state);
    return removed;
  }

  private read(): StoredState {
    if (!existsSync(this.filePath)) {
      return { version: 1, downloadDirectory: null, files: [] };
    }
    try {
      const parsed = JSON.parse(readFileSync(this.filePath, 'utf-8')) as Partial<StoredState> | null;
      const directory = typeof parsed?.downloadDirectory === 'string'
        ? parsed.downloadDirectory : null;
      const files = Array.isArray(parsed?.files)
        ? parsed.files.filter(isLocalRecord).map(normalizeRecord)
        : [];
      return { version: 1, downloadDirectory: directory, files };
    } catch {
      return { version: 1, downloadDirectory: null, files: [] };
    }
  }

  private write(state: StoredState): void {
    writeJsonAtomic(this.filePath, state);
  }
}

function isLocalRecord(value: unknown): value is LocalFileRecord {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const record = value as Partial<LocalFileRecord>;
  return typeof record.id === 'string'
    && isUuid(record.recordingId)
    && typeof record.filePath === 'string'
    && typeof record.fileName === 'string'
    && typeof record.format === 'string'
    && typeof record.sizeBytes === 'number';
}

function normalizeRecord(record: LocalFileRecord): LocalFileRecord {
  return {
    ...record,
    title: typeof record.title === 'string' ? record.title : record.fileName,
    artists: Array.isArray(record.artists)
      ? record.artists.filter((item): item is string => typeof item === 'string')
      : [],
    format: record.format as LocalAudioFormat,
    durationMs: typeof record.durationMs === 'number' ? record.durationMs : null,
    sourceProvider: typeof record.sourceProvider === 'string' ? record.sourceProvider : 'LOCAL_FILE',
    license: typeof record.license === 'string' ? record.license : null,
    licenseUrl: typeof record.licenseUrl === 'string' ? record.licenseUrl : null,
    pageUrl: typeof record.pageUrl === 'string' ? record.pageUrl : null,
    taskId: typeof record.taskId === 'string' ? record.taskId : null,
    addedAt: typeof record.addedAt === 'string' ? record.addedAt : new Date().toISOString(),
    managed: record.managed === true
  };
}
