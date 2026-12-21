import type { AuthManager } from './auth';
import {
  summarizeRecognizer,
  type RecognizerProviderView,
  type RecognizerStatus
} from './recognition-policy';

export interface RecognizerAvailability {
  status: RecognizerStatus;
  message: string;
  realProviderReady: boolean;
  realProviderIds: string[];
  mockOnly: boolean;
  checkedAt: string | null;
  providers: RecognizerProviderView[];
}

/**
 * 通过既有管理端只读接口探测「是否已配置真实识别密钥」。
 * 只拿公开字段（enabled / configReady / missingConfigItems），密钥内容永不经过渲染进程。
 */
export class RecognizerProbe {
  constructor(
    private readonly auth: AuthManager,
    private readonly log: (message: string) => void
  ) {}

  async describe(): Promise<RecognizerAvailability> {
    const outcome = await this.auth.request('GET', '/api/v1/admin/providers');
    if (!outcome.ok) {
      const message =
        outcome.statusCode === 401
          ? '未登录：无法读取识别 Provider 配置状态。'
          : outcome.statusCode === null
            ? `后端不可达：无法读取识别 Provider 配置状态（${outcome.error?.kind ?? 'UNKNOWN'}）。`
            : `读取识别 Provider 状态失败（HTTP ${outcome.statusCode} / ${outcome.error?.kind ?? 'UNKNOWN'}）。`;
      this.log(`Provider 状态读取失败：${message}`);
      return {
        status: 'UNKNOWN',
        message,
        realProviderReady: false,
        realProviderIds: [],
        mockOnly: false,
        checkedAt: new Date().toISOString(),
        providers: []
      };
    }

    const providers = Array.isArray(outcome.data) ? (outcome.data as RecognizerProviderView[]) : [];
    const summary = summarizeRecognizer(providers);
    this.log(`Provider 状态：${summary.status} ${summary.message}`);
    return {
      ...summary,
      checkedAt: new Date().toISOString(),
      providers
    };
  }
}
