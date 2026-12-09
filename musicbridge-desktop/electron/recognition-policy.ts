/**
 * 渲染端与测试共用的纯策略函数：后端就绪门禁、Mock 判定与陈旧状态提示。
 * 不引入 Node/Electron 依赖，便于用 Node 内置测试运行器直接验证。
 */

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
