import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export interface CaptureConsentState {
  granted: boolean;
  grantedAt: string | null;
  updatedAt: string | null;
}

/**
 * 系统音频采集授权（本地持久化，仅主进程可读）。
 *
 * 这里登记「用户已明确同意采集系统声音」，是开始采集的前置门禁；
 * 上传片段时另建后端授权，scope 使用 `CAPTURE_LOOPBACK`（后端 UploadScope 已支持），
 * 与手动文件导入的 `RAW_AUDIO` 在来源层区分。
 */
export class CaptureConsentStore {
  private readonly file: string;

  constructor(userDataDir: string) {
    this.file = join(userDataDir, 'capture-consent.json');
  }

  get(): CaptureConsentState {
    if (!existsSync(this.file)) {
      return { granted: false, grantedAt: null, updatedAt: null };
    }
    try {
      const parsed = JSON.parse(readFileSync(this.file, 'utf-8')) as Partial<CaptureConsentState>;
      return {
        granted: parsed.granted === true,
        grantedAt: typeof parsed.grantedAt === 'string' ? parsed.grantedAt : null,
        updatedAt: typeof parsed.updatedAt === 'string' ? parsed.updatedAt : null
      };
    } catch {
      return { granted: false, grantedAt: null, updatedAt: null };
    }
  }

  grant(): CaptureConsentState {
    const now = new Date().toISOString();
    const state: CaptureConsentState = { granted: true, grantedAt: now, updatedAt: now };
    this.write(state);
    return state;
  }

  revoke(): CaptureConsentState {
    const state: CaptureConsentState = {
      granted: false,
      grantedAt: null,
      updatedAt: new Date().toISOString()
    };
    this.write(state);
    return state;
  }

  getFile(): string {
    return this.file;
  }

  private write(state: CaptureConsentState): void {
    writeFileSync(this.file, JSON.stringify(state, null, 2), 'utf-8');
  }
}
