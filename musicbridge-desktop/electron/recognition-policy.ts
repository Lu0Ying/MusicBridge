/**
 * 渲染端与测试共用的纯策略函数：后端就绪门禁、Mock 判定与陈旧状态提示。
 * 不引入 Node/Electron 依赖，便于用 Node 内置测试运行器直接验证。
 */

/** 采集固定时长（毫秒）；渲染层不引入 wav.ts 以避免 Node 类型污染，测试断言两者一致 */
export const CAPTURE_DURATION_MS = 10000;

/** 已采集时长换算为 0–100 的采集进度百分比；音频电平不作为进度展示 */
export function captureProgressPercent(elapsedMs: number | null | undefined): number {
  if (typeof elapsedMs !== 'number' || !Number.isFinite(elapsedMs) || elapsedMs <= 0) {
    return 0;
  }
  return Math.min(100, Math.round((elapsedMs / CAPTURE_DURATION_MS) * 100));
}

export interface AcrCloudStatusInput {
  /** 后端确认的持久化配置是否就绪 */
  configReady: boolean;
  /** 当前启用状态（已保存的视图或用户勾选意图） */
  enabled: boolean;
  /** 后端报告的缺失项 */
  missingConfigItems: string[];
  accessKeyConfigured: boolean;
  accessSecretConfigured: boolean;
  /** 表单中尚未保存的输入，用于避免把已填但未保存的凭据误报为缺失 */
  accessKeyTyped?: string;
  accessSecretTyped?: string;
  hostTyped?: string;
}

/**
 * ACRCloud 配置状态单一口径：未就绪时禁止启用，并给出明确的缺失项或保存提示，
 * 避免出现「勾选已启用」与「配置不完整 · 未启用」同时出现的矛盾文案。
 */
export function describeAcrCloudStatus(input: AcrCloudStatusInput): {
  badge: string;
  missingItems: string[];
  enableAllowed: boolean;
  hint: string;
} {
  const missing = new Set<string>(input.missingConfigItems ?? []);
  if (!input.accessKeyConfigured && !input.accessKeyTyped?.trim()) {
    missing.add('access-key');
  }
  if (!input.accessSecretConfigured && !input.accessSecretTyped?.trim()) {
    missing.add('access-secret');
  }
  if (!input.hostTyped?.trim()) {
    missing.add('host');
  }
  const missingItems = [...missing];
  const enableAllowed = input.configReady && missingItems.length === 0;
  if (!enableAllowed) {
    return {
      badge: '配置不完整 · 未启用',
      missingItems,
      enableAllowed: false,
      hint: missingItems.length > 0
        ? `尚未配置完整，缺少：${missingItems.join('、')}。填写并保存后再勾选启用。`
        : '凭据已填写但尚未保存，请先点击「保存设置」，再勾选启用。'
    };
  }
  return {
    badge: input.enabled ? '配置就绪 · 已启用' : '配置就绪 · 未启用',
    missingItems: [],
    enableAllowed: true,
    hint: '凭据与 Host 已配置完成，保存后重启仍会保留。'
  };
}

export interface ReadinessGate {
  backendReady: boolean;
  authenticated: boolean;
}

export interface UploadGate extends ReadinessGate {
  busy: boolean;
  clipBusy: boolean;
  consentActive: boolean;
  selectionAccepted: boolean;
}

export interface RecognitionSubmitGate extends ReadinessGate {
  submitting: boolean;
  polling: boolean;
  clipId: string;
  consentId: string;
}

export interface ConfirmGate {
  backendReady: boolean;
  status: string;
  providerId: string | null;
  selectedCandidateId: string | null;
  confirming: boolean;
  alreadyConfirmed: boolean;
}

/** 文件选择与本地预检只读本地文件，后端未就绪时仍允许使用 */
export function canSelectClip(): boolean {
  return true;
}

export function canCreateConsent(gate: ReadinessGate, busy: boolean, clipBusy: boolean): boolean {
  return gate.backendReady && gate.authenticated && !busy && !clipBusy;
}

export function canUpload(gate: UploadGate): boolean {
  return (
    gate.backendReady &&
    gate.authenticated &&
    !gate.busy &&
    !gate.clipBusy &&
    gate.consentActive &&
    gate.selectionAccepted
  );
}

export function canSubmitRecognition(gate: RecognitionSubmitGate): boolean {
  return (
    gate.backendReady &&
    gate.authenticated &&
    !gate.submitting &&
    !gate.polling &&
    gate.clipId.trim() !== '' &&
    gate.consentId.trim() !== ''
  );
}

export function canQueryTask(gate: ReadinessGate, taskId: string, polling: boolean): boolean {
  return gate.backendReady && gate.authenticated && !polling && taskId.trim() !== '';
}

export function canRefreshLibrary(gate: ReadinessGate, loading: boolean): boolean {
  return gate.backendReady && gate.authenticated && !loading;
}

export function isMockProvider(providerId: string | null): boolean {
  return typeof providerId === 'string' && providerId.startsWith('mock-');
}

/**
 * 确认入库门禁：Mock 结果默认禁止写入曲库，避免示例数据污染正式数据；
 * 真实 Provider（或缓存回退的无 providerId 候选）不受此限制。
 */
export function canConfirmCandidate(gate: ConfirmGate): boolean {
  return (
    gate.backendReady &&
    gate.status === 'SUCCEEDED' &&
    gate.selectedCandidateId !== null &&
    !gate.confirming &&
    !gate.alreadyConfirmed &&
    !isMockProvider(gate.providerId)
  );
}

export function shouldRestoreRecognition(gate: ReadinessGate, alreadyRestored: boolean): boolean {
  return gate.backendReady && gate.authenticated && !alreadyRestored;
}

export function shouldShowStaleRecognition(backendReady: boolean, hasTask: boolean): boolean {
  return !backendReady && hasTask;
}

export function shouldShowStaleLibrary(backendReady: boolean, hasPage: boolean): boolean {
  return !backendReady && hasPage;
}

export function isTerminalStatus(status: string): boolean {
  return (
    status === 'SUCCEEDED' || status === 'NO_MATCH' || status === 'FAILED' || status === 'CANCELLED'
  );
}

/* ---------------- 系统音频采集（M1） ---------------- */

export type CaptureStartBlocker =
  | 'CONSENT_REQUIRED'
  | 'UNAUTHENTICATED'
  | 'BACKEND_NOT_READY'
  | 'ALREADY_ACTIVE';

export interface CaptureGate {
  consentGranted: boolean;
  backendReady: boolean;
  authenticated: boolean;
  state: string;
}

/** 采集属于「上传 + 识别」链路的一环：未授权、未登录或后端未就绪时一律不允许开始 */
export function captureStartBlocker(gate: CaptureGate): CaptureStartBlocker | null {
  if (!gate.consentGranted) {
    return 'CONSENT_REQUIRED';
  }
  if (!gate.backendReady) {
    return 'BACKEND_NOT_READY';
  }
  if (!gate.authenticated) {
    return 'UNAUTHENTICATED';
  }
  if (isCaptureActive(gate.state)) {
    return 'ALREADY_ACTIVE';
  }
  return null;
}

export function isCaptureActive(state: string): boolean {
  return state === 'REQUESTING' || state === 'CAPTURING' || state === 'UPLOADING';
}

export function describeCaptureBlocker(blocker: CaptureStartBlocker | null): string {
  switch (blocker) {
    case 'CONSENT_REQUIRED':
      return '尚未授权采集系统声音：请先明确同意后再开始。';
    case 'UNAUTHENTICATED':
      return '未登录：采集片段需要上传并识别，请先在工作台登录。';
    case 'BACKEND_NOT_READY':
      return '后端未就绪：采集片段需要上传并识别，请等待后端「已就绪」。';
    case 'ALREADY_ACTIVE':
      return '采集已在进行中，请先停止当前会话。';
    default:
      return '';
  }
}

/* ---------------- 采集授权的 scope 与识别轮询节奏 ---------------- */

export type ConsentScope = 'RAW_AUDIO' | 'CAPTURE_LOOPBACK';

/**
 * 上传授权 scope 表达「音频来源」：系统声音回环采集与用户导入的文件必须可区分，
 * purpose 只表达用途。后端 UploadScope 同时接受这两种取值。
 */
export function consentScopeFor(source: 'capture' | 'import'): ConsentScope {
  return source === 'capture' ? 'CAPTURE_LOOPBACK' : 'RAW_AUDIO';
}

/** 后端识别任务时限 60 秒，另加 30 秒余量作为桌面端轮询总窗口 */
export const POLL_DEADLINE_MS = 90000;
export const POLL_START_INTERVAL_MS = 1000;
export const POLL_MAX_INTERVAL_MS = 3000;

/** 轮询退避：1 秒起步，逐次翻倍，封顶 3 秒 */
export function nextPollIntervalMs(previousMs: number): number {
  if (!Number.isFinite(previousMs) || previousMs < POLL_START_INTERVAL_MS) {
    return POLL_START_INTERVAL_MS;
  }
  return Math.min(POLL_MAX_INTERVAL_MS, Math.round(previousMs * 2));
}

export function isPollDeadlineReached(elapsedMs: number): boolean {
  return elapsedMs >= POLL_DEADLINE_MS;
}

export type RecognitionTerminalState = 'SUCCEEDED' | 'NO_MATCH' | 'FAILED';

/**
 * 识别任务状态 → 采集状态。
 * 任务未终结时一律是 RECOGNIZING（不再用 DONE 表示识别完成），
 * 只有 SUCCEEDED / NO_MATCH / 失败才进入识别终态。
 */
export function captureStateForRecognition(status: string): 'RECOGNIZING' | RecognitionTerminalState {
  if (status === 'SUCCEEDED') {
    return 'SUCCEEDED';
  }
  if (status === 'NO_MATCH') {
    return 'NO_MATCH';
  }
  if (status === 'FAILED' || status === 'CANCELLED') {
    return 'FAILED';
  }
  return 'RECOGNIZING';
}

/* ---------------- 识别 Provider 可用性 ---------------- */

export type RecognizerStatus = 'READY' | 'NO_KEY' | 'UNKNOWN';

export interface RecognizerProviderView {
  providerId: string;
  capability: string;
  enabled: boolean;
  configReady: boolean;
  missingConfigItems: string[];
  runtimeDisabled: boolean;
  runtimeDisableReason: string | null;
}

export interface RecognizerSummary {
  status: RecognizerStatus;
  message: string;
  /** 是否存在已启用且配置完成的真实（非 Mock）识别 Provider */
  realProviderReady: boolean;
  realProviderIds: string[];
  /** 仅用于展示的「Mock 可用」提示，任何情况下都不得当作真实识别 */
  mockOnly: boolean;
}

/**
 * 依据管理端 Provider 状态判断「是否可能真实识别」。
 * 未配置密钥时给出明确阻塞文案，禁止用 Mock 结果冒充真实识别。
 */
export function summarizeRecognizer(providers: RecognizerProviderView[]): RecognizerSummary {
  const recognitionProviders = providers.filter((item) => item.capability === 'RECOGNITION');
  if (recognitionProviders.length === 0) {
    return {
      status: 'UNKNOWN',
      message: '后端未报告任何识曲 Provider，真实识别不可用。',
      realProviderReady: false,
      realProviderIds: [],
      mockOnly: false
    };
  }

  const real = recognitionProviders.filter((item) => !isMockProvider(item.providerId));
  const ready = real.filter((item) => item.enabled && item.configReady && !item.runtimeDisabled);
  if (ready.length > 0) {
    return {
      status: 'READY',
      message: `已配置真实识别 Provider：${ready.map((item) => item.providerId).join(' / ')}`,
      realProviderReady: true,
      realProviderIds: ready.map((item) => item.providerId),
      mockOnly: false
    };
  }

  const missing = new Set<string>();
  let disabledCount = 0;
  for (const item of real) {
    if (!item.enabled) {
      disabledCount += 1;
      continue;
    }
    if (!item.configReady) {
      for (const key of item.missingConfigItems) {
        missing.add(key);
      }
      if (item.missingConfigItems.length === 0) {
        missing.add('配置项');
      }
    }
  }
  const mockOnly = recognitionProviders.some((item) => isMockProvider(item.providerId) && item.enabled);
  const reason =
    missing.size > 0
      ? `缺少配置：${Array.from(missing).join(' / ')}`
      : disabledCount === real.length
        ? '所有真实识别 Provider 均未启用'
        : '真实识别 Provider 未就绪';
  return {
    status: 'NO_KEY',
    message: `未配置识别密钥，无法进行真实识别（${reason}）${mockOnly ? '；Mock Provider 结果不得冒充真实识别' : ''}`,
    realProviderReady: false,
    realProviderIds: [],
    mockOnly
  };
}

export interface RecognitionOutcome {
  /** 结果是否由 Mock Provider 产出：为 true 时不得作为真实识别结论展示 */
  mockProvider: boolean;
  /** 结果是否被阻断（Mock 结果视为未完成真实识别） */
  blocked: boolean;
  message: string;
}

/**
 * 把识曲任务状态翻译成界面上的一句话结论。
 * Mock Provider 返回的 SUCCEEDED 只是链路验证，必须显式标注为「非真实识别」，
 * 否则未配置 AudD 密钥时会被误读成真实识别成功。
 */
export function describeRecognitionOutcome(
  status: string,
  providerId: string | null
): RecognitionOutcome {
  const mockProvider = isMockProvider(providerId);
  if (status === 'SUCCEEDED' && mockProvider) {
    return {
      mockProvider,
      blocked: true,
      message: `识曲由 Mock Provider（${providerId}）返回：未配置识别密钥，无法进行真实识别`
    };
  }
  switch (status) {
    case 'SUCCEEDED':
      return { mockProvider, blocked: false, message: '识曲任务已成功返回候选' };
    case 'NO_MATCH':
      return { mockProvider, blocked: false, message: '识曲任务无匹配结果' };
    case 'FAILED':
      return { mockProvider, blocked: false, message: '识曲任务失败（见错误码）' };
    case 'CANCELLED':
      return { mockProvider, blocked: false, message: '识曲任务已取消' };
    default:
      return { mockProvider, blocked: false, message: '识曲任务处理中…' };
  }
}
