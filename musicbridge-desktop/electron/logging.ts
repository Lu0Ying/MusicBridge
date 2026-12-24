import { appendFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export interface LogDirCandidate {
  /** 日志里的来源标识，便于定位是哪一级目录失败 */
  label: string;
  dir: string;
}

export interface Logger {
  /** 当前生效的日志文件；null 表示无文件日志模式 */
  readonly file: string | null;
  log(message: string): void;
}

export function describeError(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

/**
 * 依次尝试候选目录并返回第一个可创建的目录。
 * 任何一级失败只上报错误后继续下一级；全部失败返回 null，调用方进入无文件日志模式。
 * 该函数不抛异常：日志目录问题不允许中断应用启动。
 */
export function resolveLogDir(
  candidates: LogDirCandidate[],
  onError: (message: string) => void
): string | null {
  for (const candidate of candidates) {
    try {
      mkdirSync(candidate.dir, { recursive: true });
      return candidate.dir;
    } catch (error) {
      onError(`日志目录 ${candidate.label} 不可用（${candidate.dir}）：${describeError(error)}`);
    }
  }
  return null;
}

/** 目录 + 文件名 → 绝对路径；没有可用目录时返回 null */
export function evidencePath(dir: string | null, fileName: string): string | null {
  return dir ? join(dir, fileName) : null;
}

/** 证据/运行日志追加写：没有目录或写入失败只上报错误，不影响主流程 */
export function safeAppendFile(
  file: string | null,
  data: string,
  onError?: (message: string) => void
): void {
  if (!file) {
    return;
  }
  try {
    appendFileSync(file, data);
  } catch (error) {
    onError?.(`写入 ${file} 失败：${describeError(error)}`);
  }
}

/** 证据文件整体写：返回是否成功；失败只上报错误 */
export function safeWriteFile(
  file: string | null,
  data: string | Buffer,
  onError?: (message: string) => void
): boolean {
  if (!file) {
    return false;
  }
  try {
    writeFileSync(file, data);
    return true;
  } catch (error) {
    onError?.(`写入 ${file} 失败：${describeError(error)}`);
    return false;
  }
}

/**
 * 创建主进程日志函数：有可用目录时追加写文件，否则（或写文件失败时）只写 stderr。
 * 日志失败永远不抛异常，避免日志问题拖垮主进程。
 */
export function createLogger(dir: string | null, fileName: string): Logger {
  const file = evidencePath(dir, fileName);
  const log = (message: string): void => {
    const line = `[${new Date().toISOString()}] ${message}`;
    if (file) {
      try {
        appendFileSync(file, `${line}\n`);
        console.log(line);
        return;
      } catch (error) {
        console.error(`[logger] 写日志失败：${describeError(error)}`);
      }
    }
    console.error(line);
  };
  return { file, log };
}
