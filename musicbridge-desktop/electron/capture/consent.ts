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
 * 后端 `upload_consent.scope` 存在 RAW_AUDIO 硬校验（`ClipService` 对 scope 精确匹配），
 * 因此采集授权不能复用后端 consent 记录：这里只登记「用户已明确同意采集系统声音」，
 * 真正上传片段仍使用既有 `POST /api/v1/consents`（scope=RAW_AUDIO），后端零改动。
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
