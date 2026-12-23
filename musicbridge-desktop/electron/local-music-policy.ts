import {
  closeSync,
  constants,
  copyFileSync,
  existsSync,
  mkdirSync,
  openSync,
  readSync,
  renameSync,
  statSync,
  unlinkSync,
  writeFileSync
} from 'node:fs';
import { dirname, extname, isAbsolute, join, parse, resolve, sep } from 'node:path';
import { probeDurationMs } from './audio-duration';

export type LocalAudioFormat = 'MP3' | 'M4A' | 'WAV' | 'FLAC' | 'OGG';

export const FORMAT_BY_EXTENSION: Record<string, LocalAudioFormat> = {
  '.mp3': 'MP3',
  '.m4a': 'M4A',
  '.wav': 'WAV',
  '.flac': 'FLAC',
  '.ogg': 'OGG'
};

export const EXTENSION_BY_FORMAT: Record<LocalAudioFormat, string> = {
  MP3: 'mp3',
  M4A: 'm4a',
  WAV: 'wav',
  FLAC: 'flac',
  OGG: 'ogg'
};

export const MIME_BY_FORMAT: Record<LocalAudioFormat, string> = {
  MP3: 'audio/mpeg',
  M4A: 'audio/mp4',
  WAV: 'audio/wav',
  FLAC: 'audio/flac',
  OGG: 'audio/ogg'
};

export interface LocalFileRecord {
  id: string;
  recordingId: string;
  title: string;
  artists: string[];
  fileName: string;
  filePath: string;
  format: LocalAudioFormat;
  sizeBytes: number;
  durationMs: number | null;
  sourceProvider: string;
  license: string | null;
  licenseUrl: string | null;
  pageUrl: string | null;
  taskId: string | null;
  addedAt: string;
  /** true 表示由 MusicBridge 下载保存到管理目录；false 表示用户导入的已有文件 */
  managed: boolean;
}

export interface LocalFileView extends LocalFileRecord {
  exists: boolean;
  sizeMatches: boolean;
  status: 'OK' | 'MISSING' | 'MODIFIED';
}

export interface LocalMusicSettings {
  downloadDirectory: string;
  defaultDirectory: string;
  configured: boolean;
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
  status: 'READY' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED' | string;
  errorCode: string | null;
  errorMessage: string | null;
  deduplicated: boolean;
  createdAt: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  error?: {
    code: string;
    message: string;
    retryable: boolean;
    details: Record<string, unknown>;
    source: string | null;
    timestamp: string | null;
  } | null;
}

export interface DownloadUpdateEvent {
  task: DownloadTaskView;
  phase: 'READY' | 'RUNNING' | 'SAVED' | 'FAILED' | 'CANCELLED';
  localFile: LocalFileView | null;
  error: string | null;
}

export interface TargetPathResult {
  targetPath: string;
  relativePath: string;
  directoryPath: string;
}

const UUID_PATTERN =
  /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

const RESERVED_WINDOWS_NAMES = new Set([
  'CON', 'PRN', 'AUX', 'NUL',
  'COM1', 'COM2', 'COM3', 'COM4', 'COM5', 'COM6', 'COM7', 'COM8', 'COM9',
  'LPT1', 'LPT2', 'LPT3', 'LPT4', 'LPT5', 'LPT6', 'LPT7', 'LPT8', 'LPT9'
]);

export function isUuid(value: unknown): value is string {
  return typeof value === 'string' && UUID_PATTERN.test(value);
}

/** 文件名片段消毒：去非法字符、控制字符、路径分隔符、尾随点空格，限制长度并处理 Windows 保留名 */
export function sanitizeFileSegment(raw: string | null | undefined, fallback: string,
                                    maxLength = 80): string {
  const source = typeof raw === 'string' ? raw : '';
  let cleaned = source
    .normalize('NFKC')
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/[<>:"/\\|?*]/g, '_')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/[. ]+$/g, '')
    .replace(/^[. ]+/g, '');
  cleaned = Array.from(cleaned).slice(0, Math.max(1, maxLength)).join('').trim()
    .replace(/[. ]+$/g, '').replace(/^[. ]+/g, '');
  if (!cleaned || cleaned === '.' || cleaned === '..') {
    return fallback;
  }
  const stem = cleaned.split('.')[0].toUpperCase();
  if (RESERVED_WINDOWS_NAMES.has(stem)) {
    cleaned = `_${cleaned}`;
  }
  return cleaned;
}

export function isAudioFormatName(raw: string | null | undefined): boolean {
  return normalizeAudioFormat(raw) !== null;
}

export function normalizeAudioFormat(raw: string | null | undefined): LocalAudioFormat | null {
  if (!raw) {
    return null;
  }
  const upper = raw.trim().toUpperCase();
  return upper === 'MP3' || upper === 'M4A' || upper === 'WAV' || upper === 'FLAC' || upper === 'OGG'
    ? upper
    : null;
}

export function buildSafeRelativePath(artist: string | null | undefined, title: string | null | undefined,
                                      format: string): string {
  const resolved = normalizeAudioFormat(format);
  if (!resolved) {
    throw new Error('不支持的音频格式');
  }
  const artistSegment = sanitizeFileSegment(artist, 'Unknown Artist', 60);
  const titleSegment = sanitizeFileSegment(title, 'Unknown Title', 80);
  return `${artistSegment}/${titleSegment}.${EXTENSION_BY_FORMAT[resolved]}`;
}

/** 校验用户设置的保存目录：必须绝对路径、非根目录、无控制字符 */
export function validateDownloadDirectory(raw: unknown): string {
  if (typeof raw !== 'string') {
    throw new Error('保存目录必须是字符串');
  }
  const trimmed = raw.trim();
  if (!trimmed) {
    throw new Error('保存目录不能为空');
  }
  if (trimmed.length > 512 || /[\u0000-\u001f\u007f]/.test(trimmed)) {
    throw new Error('保存目录包含非法字符或过长');
  }
  if (!isAbsolute(trimmed)) {
    throw new Error('保存目录必须使用绝对路径');
  }
  const resolved = resolve(trimmed);
  if (resolved === parse(resolved).root) {
    throw new Error('不能直接使用文件系统根目录作为保存目录');
  }
  return resolved;
}

/** 生成不会覆盖已有文件的最终路径；同名时追加 (2)、(3)… */
export function resolveSafeTargetPath(
  rootDir: string,
  title: string | null | undefined,
  artists: readonly string[] | null | undefined,
  format: string,
  exists: (candidate: string) => boolean = existsSync
): TargetPathResult {
  const root = validateDownloadDirectory(rootDir);
  const firstArtist = artists?.find((item) => typeof item === 'string' && item.trim()) ?? '';
  const relative = buildSafeRelativePath(firstArtist, title, format);
  const relativeDir = relative.split('/')[0];
  const baseName = relative.split('/')[1];
  const extension = extname(baseName);
  const stem = baseName.slice(0, baseName.length - extension.length);
  const directoryPath = resolve(root, relativeDir);
  assertInside(root, directoryPath);
  let candidate = resolve(directoryPath, baseName);
  assertInside(root, candidate);
  if (!exists(candidate)) {
    return { targetPath: candidate, relativePath: `${relativeDir}${sep}${baseName}`, directoryPath };
  }
  for (let index = 2; index <= 999; index += 1) {
    const nextName = `${stem} (${index})${extension}`;
    candidate = resolve(directoryPath, nextName);
    assertInside(root, candidate);
    if (!exists(candidate)) {
      return { targetPath: candidate, relativePath: `${relativeDir}${sep}${nextName}`, directoryPath };
    }
  }
  throw new Error('同名文件过多，无法生成安全文件名');
}

function assertInside(root: string, candidate: string): void {
  const normalizedRoot = resolve(root);
  const normalizedCandidate = resolve(candidate);
  const prefix = normalizedRoot.endsWith(sep) ? normalizedRoot : normalizedRoot + sep;
  if (normalizedCandidate === normalizedRoot || !normalizedCandidate.startsWith(prefix)) {
    throw new Error('目标路径超出保存目录范围');
  }
}

export function sniffAudioHeader(header: Buffer): LocalAudioFormat | null {
  if (header.length >= 3 && header.toString('latin1', 0, 3) === 'ID3') {
    return 'MP3';
  }
  if (header.length >= 2 && header[0] === 0xff && (header[1] & 0xe0) === 0xe0) {
    const layerBits = (header[1] >> 1) & 0x03;
    return layerBits === 0 ? null : 'MP3';
  }
  if (header.length >= 12 && header.toString('latin1', 0, 4) === 'RIFF'
      && header.toString('latin1', 8, 12) === 'WAVE') {
    return 'WAV';
  }
  if (header.length >= 4 && header.toString('latin1', 0, 4) === 'fLaC') {
    return 'FLAC';
  }
  if (header.length >= 4 && header.toString('latin1', 0, 4) === 'OggS') {
    return 'OGG';
  }
  if (header.length >= 8 && header.toString('latin1', 4, 8) === 'ftyp') {
    return 'M4A';
  }
  return null;
}

export interface InspectedDownloadFile {
  valid: boolean;
  format: LocalAudioFormat | null;
  sizeBytes: number;
  durationMs: number | null;
  reasons: string[];
}

/** 校验落盘文件：存在、非空、大小与期望一致、音频魔法头匹配扩展/格式、尝试读取时长 */
export function inspectDownloadedFile(
  filePath: string,
  options: {
    expectedFormat?: string | null;
    expectedSizeBytes?: number | null;
    maxDurationProbeBytes?: number;
  } = {}
): InspectedDownloadFile {
  const reasons: string[] = [];
  let sizeBytes = 0;
  let format: LocalAudioFormat | null = null;
  let durationMs: number | null = null;
  try {
    const stat = statSync(filePath);
    if (!stat.isFile()) {
      reasons.push('目标不是普通文件');
    }
    sizeBytes = stat.size;
  } catch {
    reasons.push('文件不存在或无法读取');
  }
  if (sizeBytes <= 0) {
    reasons.push('文件为空');
  }
  const expectedSize = options.expectedSizeBytes;
  if (expectedSize !== null && expectedSize !== undefined && expectedSize > 0
      && sizeBytes !== expectedSize) {
    reasons.push(`文件大小不一致（预期 ${expectedSize} 字节，实际 ${sizeBytes} 字节）`);
  }
  const header = readHeader(filePath, 32);
  if (!header) {
    reasons.push('无法读取文件头');
  } else {
    format = sniffAudioHeader(header);
    if (!format) {
      const preview = header.toString('utf8', 0, Math.min(header.length, 32)).trimStart();
      if (preview.startsWith('<')) {
        reasons.push('文件内容像是 HTML/文本错误页，不是音频文件');
      } else {
        reasons.push('无法识别的音频文件头');
      }
    }
  }
  const expected = normalizeAudioFormat(options.expectedFormat);
  if (expected && format && expected !== format) {
    reasons.push(`文件格式与期望不一致（期望 ${expected}，实际 ${format}）`);
  }
  if (reasons.length === 0 && sizeBytes > 0 && sizeBytes <= (options.maxDurationProbeBytes ?? 64 * 1024 * 1024)) {
    durationMs = probeDurationMs(filePath);
  }
  return { valid: reasons.length === 0, format, sizeBytes, durationMs, reasons };
}

function readHeader(filePath: string, length: number): Buffer | null {
  try {
    const fd = openSync(filePath, 'r');
    try {
      const buffer = Buffer.alloc(length);
      const read = readSync(fd, buffer, 0, length, 0);
      return buffer.subarray(0, read);
    } finally {
      closeSync(fd);
    }
  } catch {
    return null;
  }
}

export function checkLocalRecord(record: LocalFileRecord): LocalFileView {
  try {
    const stat = statSync(record.filePath);
    if (!stat.isFile()) {
      return { ...record, exists: false, sizeMatches: false, status: 'MISSING' };
    }
    const sizeMatches = stat.size === record.sizeBytes;
    return {
      ...record,
      exists: true,
      sizeMatches,
      status: sizeMatches ? 'OK' : 'MODIFIED'
    };
  } catch {
    return { ...record, exists: false, sizeMatches: false, status: 'MISSING' };
  }
}

export function prepareDownloadDirectory(directory: string): void {
  const resolved = validateDownloadDirectory(directory);
  mkdirSync(resolved, { recursive: true });
}

/** 原子写入 JSON：先写临时文件再 rename，避免进程中断留下半截索引 */
export function writeJsonAtomic(filePath: string, value: unknown): void {
  mkdirSync(dirname(filePath), { recursive: true });
  const temp = `${filePath}.tmp-${process.pid}-${Date.now()}`;
  writeFileSync(temp, JSON.stringify(value, null, 2), { encoding: 'utf-8', mode: 0o600 });
  try {
    renameSync(temp, filePath);
  } catch (error) {
    try {
      unlinkSync(temp);
    } catch {
      // ignore cleanup failure
    }
    throw error;
  }
}

export function copyFileExclusive(source: string, target: string): void {
  copyFileSync(source, target, constants.COPYFILE_EXCL);
}

export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes) || bytes < 0) {
    return '—';
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  if (bytes < 1024 * 1024 * 1024) {
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function baseNameOf(filePath: string): string {
  const parts = filePath.split(/[\\/]/);
  return parts[parts.length - 1] || filePath;
}

export function samePath(left: string, right: string): boolean {
  return join(resolve(left)) === join(resolve(right));
}

export function isSupportedMediaExtension(filePath: string): boolean {
  return extname(filePath).toLowerCase() in FORMAT_BY_EXTENSION;
}
