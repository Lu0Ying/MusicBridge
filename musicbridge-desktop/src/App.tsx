import { useEffect, useRef, useState } from 'react';
import type {
  AppConfig,
  AuthPublicStatus,
  ClipRecord,
  ClipSelection,
  ConsentRecord,
  LibraryItem,
  LibraryPage,
  LibraryRelease,
  ProbeResult,
  RecognitionConfirmResult,
  RecognitionStatus,
  RecognitionSubmitResult,
  RecognitionTask,
  RuntimeStatus
} from './types';
import {
  canConfirmCandidate,
  canCreateConsent,
  canQueryTask,
  canRefreshLibrary,
  canSubmitRecognition,
  canUpload,
  isMockProvider,
  isTerminalStatus,
  shouldRestoreRecognition,
  shouldShowStaleLibrary,
  shouldShowStaleRecognition
} from '../electron/recognition-policy';

const LAST_RECOGNITION_KEY = 'musicbridge.lastRecognitionId';
const POLL_MAX_ATTEMPTS = 60;
const POLL_MAX_DURATION_MS = 65000;
const POLL_MAX_NETWORK_ERRORS = 3;

const RECOGNITION_STATUS_LABEL: Record<RecognitionStatus, string> = {
  PENDING: '排队中',
  RUNNING: '识别中',
  SUCCEEDED: '识别成功',
  NO_MATCH: '无匹配',
  FAILED: '失败',
  CANCELLED: '已取消'
};

function pollDelayMs(attempt: number): number {
  if (attempt <= 2) {
    return 1000;
  }
  if (attempt <= 4) {
    return 2000;
  }
  return 3000;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function formatDurationMs(ms: number | null): string {
  if (ms === null || ms <= 0) {
    return '—';
  }
  const totalSeconds = Math.round(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

function formatConfidence(value: number | null): string {
  return value === null ? '—' : `${Math.round(value * 100)}%`;
}

function formatExternalIds(ids: Record<string, string>): string {
  const entries = Object.entries(ids);
  return entries.length === 0 ? '—' : entries.map(([key, value]) => `${key}=${value}`).join(' · ');
}

function formatAlbum(release: LibraryRelease | null): string {
  const title = release?.title?.trim();
  return title ? title : '未知专辑';
}

const STATE_LABEL: Record<RuntimeStatus['state'], string> = {
  STARTING: '启动中',
  UP: '已就绪',
  NOT_READY: '存活但未就绪',
  DOWN: '后端未启动',
  STOPPING: '停止中'
};

function formatTime(value: string | null): string {
  if (!value) {
    return '尚未检查';
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false });
}

function formatRemaining(ms: number | null): string {
  if (ms === null) {
    return '—';
  }
  if (ms <= 0) {
    return '已过期';
  }
  const days = Math.floor(ms / 86400000);
  const hours = Math.floor((ms % 86400000) / 3600000);
  const minutes = Math.floor((ms % 3600000) / 60000);
  if (days > 0) {
    return `${days} 天 ${hours} 小时`;
  }
  if (hours > 0) {
    return `${hours} 小时 ${minutes} 分钟`;
  }
  return `${minutes} 分钟`;
}

function describeProbe(probe: ProbeResult | null): string {
  if (!probe) {
    return '—';
  }
  return probe.ok ? `HTTP ${probe.statusCode ?? '—'}（通过）` : `HTTP ${probe.statusCode ?? '无响应'}（未通过）`;
}

function formatBytes(bytes: number): string {
  if (bytes <= 0) {
    return '0 字节';
  }
  return `${bytes} 字节（${(bytes / 1048576).toFixed(2)} MB）`;
}

export default function App(): JSX.Element {
  const [config, setConfig] = useState<AppConfig | null>(null);
  const [status, setStatus] = useState<RuntimeStatus | null>(null);
  const [auth, setAuth] = useState<AuthPublicStatus | null>(null);
  const [input, setInput] = useState('');
  const [username, setUsername] = useState('local');
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState('');
  const [loginError, setLoginError] = useState('');
  const [verifyResult, setVerifyResult] = useState('');
  const [busy, setBusy] = useState('');
  const [evidenceDir, setEvidenceDir] = useState('');
  const [evidenceFile, setEvidenceFile] = useState('');
  const [clipSelection, setClipSelection] = useState<ClipSelection | null>(null);
  const [consent, setConsent] = useState<ConsentRecord | null>(null);
  const [retentionDays, setRetentionDays] = useState('1');
  const [clipBusy, setClipBusy] = useState('');
  const [clipError, setClipError] = useState('');
  const [clipResult, setClipResult] = useState<ClipRecord | null>(null);

  const [recognitionClipId, setRecognitionClipId] = useState('');
  const [recognitionConsentId, setRecognitionConsentId] = useState('');
  const [recognitionSubmitting, setRecognitionSubmitting] = useState(false);
  const [recognitionSubmit, setRecognitionSubmit] = useState<RecognitionSubmitResult | null>(null);
  const [recognitionTask, setRecognitionTask] = useState<RecognitionTask | null>(null);
  const [recognitionError, setRecognitionError] = useState('');
  const [recognitionNotice, setRecognitionNotice] = useState('');
  const [polling, setPolling] = useState(false);
  const [pollProgress, setPollProgress] = useState(0);
  const [taskIdInput, setTaskIdInput] = useState('');
  const [selectedCandidateId, setSelectedCandidateId] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [confirmResult, setConfirmResult] = useState<RecognitionConfirmResult | null>(null);
  const [libraryPage, setLibraryPage] = useState<LibraryPage | null>(null);
  const [libraryError, setLibraryError] = useState('');
  const [libraryLoading, setLibraryLoading] = useState(false);
  const [libraryDetailId, setLibraryDetailId] = useState<string | null>(null);
  const [libraryDetail, setLibraryDetail] = useState<LibraryItem | null>(null);
  const [libraryDetailLoading, setLibraryDetailLoading] = useState(false);
  const [libraryDetailError, setLibraryDetailError] = useState('');
  const pollTokenRef = useRef(0);
  const restoredRecognitionRef = useRef(false);
  const libraryLoadedRef = useRef(false);
  const authenticated = auth?.authenticated ?? false;
  const backendReady = (status?.state ?? 'DOWN') === 'UP';

  useEffect(() => {
    let alive = true;
    const unsubscribeStatus = window.musicbridge.onStatus((next) => {
      if (alive) {
        setStatus(next);
      }
    });
    const unsubscribeAuth = window.musicbridge.onAuthStatus((next) => {
      if (alive) {
        setAuth(next);
      }
    });

    Promise.all([
      window.musicbridge.getConfig(),
      window.musicbridge.getStatus(),
      window.musicbridge.getEvidenceDir(),
      window.musicbridge.getAuthStatus(),
      window.musicbridge.getClipSelection()
    ])
      .then(([loadedConfig, loadedStatus, dir, authStatus, clipInfo]) => {
        if (!alive) {
          return;
        }
        setConfig(loadedConfig);
        setInput(loadedConfig.apiBaseUrl);
        setStatus(loadedStatus);
        setEvidenceDir(dir);
        setAuth(authStatus);
        setClipSelection(clipInfo);
      })
      .catch((error: unknown) => {
        if (alive) {
          setNotice(`初始化失败：${error instanceof Error ? error.message : String(error)}`);
        }
      });

    const refresh = window.setInterval(() => {
      window.musicbridge.refreshStatus().catch(() => undefined);
    }, 10000);

    return () => {
      alive = false;
      unsubscribeStatus();
      unsubscribeAuth();
      window.clearInterval(refresh);
    };
  }, []);

  // 上传成功后自动带入 clipId / consentId，仍允许手动修改（用于刷新后重新提交）
  useEffect(() => {
    if (clipResult) {
      setRecognitionClipId(clipResult.clipId);
      setRecognitionConsentId(clipResult.consentId);
    }
  }, [clipResult]);

  // 刷新或重开应用后，凭本机保存的任务 ID 查询已有任务（localStorage 不含任何令牌）
  useEffect(() => {
    if (!shouldRestoreRecognition({ backendReady, authenticated }, restoredRecognitionRef.current)) {
      return;
    }
    restoredRecognitionRef.current = true;
    const stored = localStorage.getItem(LAST_RECOGNITION_KEY);
    if (!stored) {
      return;
    }
    setTaskIdInput(stored);
    setRecognitionNotice(`已从本机恢复最近任务 ${stored}，正在查询…`);
    void queryTaskOnce(stored, true);
  }, [authenticated, backendReady]);

  // 登录后自动加载一次曲库；注销后允许下次登录重新加载
  useEffect(() => {
    if (!authenticated || !backendReady) {
      libraryLoadedRef.current = false;
      return;
    }
    if (libraryLoadedRef.current) {
      return;
    }
    libraryLoadedRef.current = true;
    void loadLibrary(0);
  }, [authenticated, backendReady]);

  async function handleSave(): Promise<void> {
    setBusy('save');
    setNotice('');
    try {
      const saved = await window.musicbridge.updateApiBaseUrl(input);
      setConfig(saved);
      setInput(saved.apiBaseUrl);
      setStatus(await window.musicbridge.getStatus());
      setNotice('API Base URL 已保存到本机用户配置，并已重新检查。');
    } catch (error) {
      setNotice(`保存失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleRefresh(): Promise<void> {
    setBusy('refresh');
    setNotice('');
    try {
      setStatus(await window.musicbridge.refreshStatus());
    } catch (error) {
      setNotice(`检查失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleLogin(): Promise<void> {
    setBusy('login');
    setLoginError('');
    setVerifyResult('');
    try {
      const outcome = await window.musicbridge.login(username, password);
      setAuth(outcome.status);
      if (outcome.error) {
        setLoginError(`${outcome.error.kind} · ${outcome.error.message}`);
      } else {
        setPassword('');
        setNotice(`登录成功：userId=${outcome.status.userId ?? '未知'}`);
      }
    } catch (error) {
      setLoginError(`登录请求异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleLogout(): Promise<void> {
    setBusy('logout');
    setLoginError('');
    setVerifyResult('');
    setConsent(null);
    setClipResult(null);
    setClipError('');
    try {
      const outcome = await window.musicbridge.logout();
      setAuth(outcome.status);
      setNotice(
        outcome.error
          ? `注销完成（本地令牌已清除）：${outcome.error.message}`
          : '已注销，本地令牌已清除'
      );
    } catch (error) {
      setNotice(`注销失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleVerify(): Promise<void> {
    setBusy('verify');
    setNotice('');
    try {
      const result = await window.musicbridge.requestApi('GET', '/api/v1/auth/me');
      setVerifyResult(
        result.ok
          ? `通过 · HTTP ${result.statusCode} · ${result.durationMs} ms · ${JSON.stringify(result.data)}`
          : `失败 · HTTP ${result.statusCode ?? '无响应'} · ${result.error?.kind ?? ''} ${
              result.error?.message ?? ''
            }`
      );
      setAuth(await window.musicbridge.getAuthStatus());
    } catch (error) {
      setVerifyResult(`请求异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleStart(): Promise<void> {
    setBusy('start');
    setNotice('');
    try {
      setStatus(await window.musicbridge.startBackend());
    } catch (error) {
      setNotice(`启动失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleStop(): Promise<void> {
    setBusy('stop');
    setNotice('');
    try {
      setStatus(await window.musicbridge.stopBackend());
    } catch (error) {
      setNotice(`停止失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleCapture(): Promise<void> {
    setBusy('capture');
    setNotice('');
    try {
      const file = await window.musicbridge.captureScreenshot();
      setEvidenceFile(file ? `窗口截图已保存：${file}` : '当前没有可截图的窗口');
    } catch (error) {
      setNotice(`截图失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  }

  async function handleSelectClip(): Promise<void> {
    setClipBusy('select');
    setClipError('');
    setClipResult(null);
    try {
      const selection = await window.musicbridge.selectClipFile();
      if (selection) {
        setClipSelection(selection);
      }
    } catch (error) {
      setClipError(`选择文件失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setClipBusy('');
    }
  }

  async function handleCreateConsent(): Promise<void> {
    if (!canCreateConsent({ backendReady, authenticated }, busy !== '', clipBusy !== '')) {
      setClipError(
        `后端未连接（${STATE_LABEL[state]}）或未登录：创建授权已停用，请等待后端就绪后重试。`
      );
      return;
    }
    const days = Number(retentionDays);
    if (!Number.isInteger(days) || days < 1 || days > 365) {
      setClipError('保留天数必须是 1–365 的整数');
      return;
    }
    setClipBusy('consent');
    setClipError('');
    setClipResult(null);
    try {
      const outcome = await window.musicbridge.createConsent(days);
      setConsent(outcome.consent);
      if (outcome.error) {
        setClipError(`创建授权失败：${outcome.error.kind} · ${outcome.error.message}`);
      }
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
    } catch (error) {
      setClipError(`创建授权异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setClipBusy('');
    }
  }

  async function handleUploadClip(): Promise<void> {
    if (!consent) {
      return;
    }
    if (
      !canUpload({
        backendReady,
        authenticated,
        busy: busy !== '',
        clipBusy: clipBusy !== '',
        consentActive: consent.active,
        selectionAccepted: clipSelection?.accepted === true
      })
    ) {
      setClipError('后端未连接或上传前置条件不满足：上传已停用，请等待后端就绪后重试。');
      return;
    }
    setClipBusy('upload');
    setClipError('');
    setClipResult(null);
    try {
      const outcome = await window.musicbridge.uploadClip(consent.id);
      setClipResult(outcome.clip);
      if (outcome.error) {
        setClipError(
          outcome.endpointMissing
            ? `未上传：${outcome.error.message}`
            : `上传失败：${outcome.error.kind} · ${outcome.error.message}`
        );
      }
      if (outcome.unauthorized) {
        setConsent(null);
        setAuth(await window.musicbridge.getAuthStatus());
      }
    } catch (error) {
      setClipError(`上传异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setClipBusy('');
    }
  }

  function applyTask(task: RecognitionTask): void {
    setRecognitionTask(task);
    setSelectedCandidateId((previous) => {
      if (previous && task.candidates.some((item) => item.candidateId === previous)) {
        return previous;
      }
      return task.candidates[0]?.candidateId ?? null;
    });
  }

  async function queryTaskOnce(recognitionId: string, autoPoll: boolean): Promise<void> {
    setRecognitionError('');
    try {
      const outcome = await window.musicbridge.getRecognition(recognitionId);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.task) {
        setRecognitionError(
          `查询任务失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      applyTask(outcome.task);
      setTaskIdInput(outcome.task.recognitionId);
      localStorage.setItem(LAST_RECOGNITION_KEY, outcome.task.recognitionId);
      if (autoPoll && !isTerminalStatus(outcome.task.status)) {
        void pollRecognition(outcome.task.recognitionId);
      }
    } catch (error) {
      setRecognitionError(`查询任务异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  /** 有界轮询：最多 60 次 / 65 秒；终态停止；连续网络错误达到上限停止 */
  async function pollRecognition(recognitionId: string): Promise<void> {
    pollTokenRef.current += 1;
    const token = pollTokenRef.current;
    setPolling(true);
    setRecognitionError('');
    setPollProgress(0);
    const startedAt = Date.now();
    let attempt = 0;
    let networkErrors = 0;
    try {
      while (pollTokenRef.current === token) {
        attempt += 1;
        setPollProgress(attempt);
        const outcome = await window.musicbridge.getRecognition(recognitionId);
        if (pollTokenRef.current !== token) {
          return;
        }
        if (!outcome.ok) {
          if (outcome.unauthorized) {
            setAuth(await window.musicbridge.getAuthStatus());
            setRecognitionError('登录已失效，轮询已停止，请重新登录后重试。');
            return;
          }
          if (outcome.statusCode === null) {
            networkErrors += 1;
            if (networkErrors >= POLL_MAX_NETWORK_ERRORS) {
              setRecognitionError(
                `连续 ${networkErrors} 次网络错误，已停止轮询：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? ''}`
              );
              return;
            }
          } else {
            setRecognitionError(
              `轮询失败（HTTP ${outcome.statusCode}）：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? ''}`
            );
            return;
          }
        } else {
          networkErrors = 0;
          if (!outcome.task) {
            setRecognitionError('查询响应缺少任务数据，已停止轮询。');
            return;
          }
          applyTask(outcome.task);
          if (isTerminalStatus(outcome.task.status)) {
            return;
          }
        }
        if (attempt >= POLL_MAX_ATTEMPTS || Date.now() - startedAt >= POLL_MAX_DURATION_MS) {
          setRecognitionError(
            `轮询已达上限（${POLL_MAX_ATTEMPTS} 次 / ${POLL_MAX_DURATION_MS / 1000} 秒），已停止；任务可能仍在处理，可稍后凭任务 ID 手动查询。`
          );
          return;
        }
        await sleep(pollDelayMs(attempt));
      }
    } finally {
      if (pollTokenRef.current === token) {
        setPolling(false);
      }
    }
  }

  function handleStopPolling(): void {
    pollTokenRef.current += 1;
    setPolling(false);
    setRecognitionNotice('已手动停止轮询；任务仍可能在处理后端执行，稍后可凭任务 ID 重新查询。');
  }

  async function handleSubmitRecognition(): Promise<void> {
    const clipId = recognitionClipId.trim();
    const consentId = recognitionConsentId.trim();
    if (!clipId || !consentId) {
      setRecognitionError('请填写 clipId 与 consentId（可通过上方文件上传获得）');
      return;
    }
    if (
      !canSubmitRecognition({
        backendReady,
        authenticated,
        submitting: recognitionSubmitting,
        polling,
        clipId,
        consentId
      })
    ) {
      setRecognitionError('后端未连接或登录已失效：识曲提交已停用，请等待后端就绪后重试。');
      return;
    }
    pollTokenRef.current += 1;
    setPolling(false);
    setRecognitionSubmitting(true);
    setRecognitionError('');
    setRecognitionNotice('');
    setRecognitionTask(null);
    setRecognitionSubmit(null);
    setSelectedCandidateId(null);
    setConfirmResult(null);
    try {
      const outcome = await window.musicbridge.submitRecognition(clipId, consentId);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.submit) {
        setRecognitionError(
          `提交失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      const submit = outcome.submit;
      setRecognitionSubmit(submit);
      setTaskIdInput(submit.recognitionId);
      localStorage.setItem(LAST_RECOGNITION_KEY, submit.recognitionId);
      setRecognitionNotice(
        submit.deduplicated ? '后端返回已有任务（幂等复用，未新建）。' : '已创建识曲任务（HTTP 202）。'
      );
      void pollRecognition(submit.recognitionId);
    } catch (error) {
      setRecognitionError(`提交异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setRecognitionSubmitting(false);
    }
  }

  async function handleQueryTask(): Promise<void> {
    const id = taskIdInput.trim();
    if (!id) {
      setRecognitionError('请输入任务 ID（recognitionId）');
      return;
    }
    if (!canQueryTask({ backendReady, authenticated }, id, polling)) {
      setRecognitionError('后端未连接或正在轮询：任务查询已停用，请等待后端就绪后重试。');
      return;
    }
    pollTokenRef.current += 1;
    setPolling(false);
    setConfirmResult(null);
    setRecognitionNotice('');
    await queryTaskOnce(id, true);
  }

  async function handleConfirmCandidate(): Promise<void> {
    if (!recognitionTask || !selectedCandidateId || confirming) {
      return;
    }
    if (isMockProvider(recognitionTask.providerId)) {
      setRecognitionError(
        `Mock 示例结果（providerId=${recognitionTask.providerId}）默认禁止入库；请使用隔离测试账号或真实 Provider 验证确认流程。`
      );
      return;
    }
    if (
      !canConfirmCandidate({
        backendReady,
        status: recognitionTask.status,
        providerId: recognitionTask.providerId,
        selectedCandidateId,
        confirming,
        alreadyConfirmed
      })
    ) {
      setRecognitionError('后端未连接或任务状态不允许确认，请等待后端就绪后重试。');
      return;
    }
    setConfirming(true);
    setRecognitionError('');
    setRecognitionNotice('');
    try {
      const outcome = await window.musicbridge.confirmCandidate(
        recognitionTask.recognitionId,
        selectedCandidateId,
        true
      );
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.result) {
        setRecognitionError(
          `确认失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      setConfirmResult(outcome.result);
      setRecognitionNotice(
        outcome.result.addedToLibrary
          ? '候选已确认并加入个人曲库；后端幂等，重复确认不会重复入库。'
          : '候选已确认（未加入曲库）。'
      );
      void loadLibrary(0);
    } catch (error) {
      setRecognitionError(`确认异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setConfirming(false);
    }
  }

  async function loadLibrary(page: number): Promise<void> {
    if (!canRefreshLibrary({ backendReady, authenticated }, false)) {
      setLibraryError('后端未连接或未登录：曲库加载已停用，请等待后端就绪后重试。');
      return;
    }
    setLibraryLoading(true);
    setLibraryError('');
    try {
      const outcome = await window.musicbridge.listLibrary(page, 20);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.page) {
        setLibraryError(
          `曲库加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      setLibraryPage(outcome.page);
    } catch (error) {
      setLibraryError(`曲库加载异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setLibraryLoading(false);
    }
  }

  async function openLibraryDetail(recordingId: string): Promise<void> {
    setLibraryDetailId(recordingId);
    setLibraryDetail(null);
    setLibraryDetailError('');
    if (!canRefreshLibrary({ backendReady, authenticated }, false)) {
      setLibraryDetailError('后端未连接或未登录：曲目详情加载已停用，请等待后端就绪后重试。');
      return;
    }
    setLibraryDetailLoading(true);
    try {
      const outcome = await window.musicbridge.getLibraryRecording(recordingId);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.item) {
        setLibraryDetailError(
          `详情加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`
        );
        return;
      }
      setLibraryDetail(outcome.item);
    } catch (error) {
      setLibraryDetailError(`详情加载异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setLibraryDetailLoading(false);
    }
  }

  function closeLibraryDetail(): void {
    setLibraryDetailId(null);
    setLibraryDetail(null);
    setLibraryDetailError('');
  }

  const health = status?.health ?? null;
  const ready = status?.ready ?? null;
  const state = status?.state ?? 'DOWN';
  const mockTask = recognitionTask !== null && isMockProvider(recognitionTask.providerId);
  const alreadyConfirmed =
    confirmResult !== null && selectedCandidateId !== null && confirmResult.candidateId === selectedCandidateId;

  return (
    <main className="app">
      <header className="masthead">
        <div>
          <h1>MusicBridge</h1>
          <p className="subtitle">Phase 2.1 曲库专辑与详情 · Electron + React + TypeScript</p>
        </div>
        <div className={`state state-${state.toLowerCase()}`}>{STATE_LABEL[state]}</div>
      </header>

      <section>
        <h2>连接配置</h2>
        <div className="field">
          <label htmlFor="api-base-url">API Base URL</label>
          <input
            id="api-base-url"
            value={input}
            spellCheck={false}
            onChange={(event) => setInput(event.target.value)}
            disabled={!config}
          />
          <button type="button" onClick={() => void handleSave()} disabled={!config || busy !== ''}>
            {busy === 'save' ? '保存中…' : '保存并检查'}
          </button>
        </div>
        <dl className="facts">
          <div>
            <dt>当前生效地址</dt>
            <dd>{config?.apiBaseUrl ?? '加载中…'}</dd>
          </div>
          <div>
            <dt>存活探测路径</dt>
            <dd>{config?.healthPath ?? '加载中…'}</dd>
          </div>
          <div>
            <dt>就绪探测路径</dt>
            <dd>{config?.readyPath ?? '加载中…'}</dd>
          </div>
          <div>
            <dt>请求超时 / 自动刷新</dt>
            <dd>{config ? `${config.requestTimeoutMs} ms / ${config.healthRefreshMs} ms` : '加载中…'}</dd>
          </div>
        </dl>
      </section>

      <section>
        <h2>后端连接状态</h2>
        <div className="status-line">
          <span className={`marker marker-${state.toLowerCase()}`} aria-hidden="true" />
          <span className="status-text">{status ? status.message : '正在读取状态…'}</span>
        </div>
        <dl className="facts">
          <div>
            <dt>最近检查时间</dt>
            <dd>{formatTime(status?.checkedAt ?? null)}</dd>
          </div>
        </dl>

        <div className="probe">
          <h3>
            <code>{config?.healthPath ?? '/health'}</code> 进程存活
          </h3>
          <dl className="facts">
            <div>
              <dt>结果</dt>
              <dd>{describeProbe(health)}</dd>
            </div>
            <div>
              <dt>耗时</dt>
              <dd>{health ? `${health.durationMs} ms` : '—'}</dd>
            </div>
            <div>
              <dt>请求地址</dt>
              <dd>{health?.url ?? '—'}</dd>
            </div>
          </dl>
          {health?.failure ? (
            <p className="failure">
              失败原因：{health.failure.kind} · {health.failure.message}
            </p>
          ) : null}
        </div>

        <div className="probe">
          <h3>
            <code>{config?.readyPath ?? '/ready'}</code> 业务就绪（MySQL）
          </h3>
          {health && !health.ok ? (
            <p className="skipped">未执行：存活检查未通过</p>
          ) : (
            <>
              <dl className="facts">
                <div>
                  <dt>结果</dt>
                  <dd>{describeProbe(ready)}</dd>
                </div>
                <div>
                  <dt>耗时</dt>
                  <dd>{ready ? `${ready.durationMs} ms` : '—'}</dd>
                </div>
                <div>
                  <dt>公开状态字段</dt>
                  <dd>{ready?.detail ?? '—'}</dd>
                </div>
              </dl>
              {ready?.failure ? (
                <p className="failure">
                  失败原因：{ready.failure.kind} · {ready.failure.message}
                  {ready.detail ? ` · ${ready.detail}` : ''}
                </p>
              ) : null}
            </>
          )}
        </div>

        <button type="button" onClick={() => void handleRefresh()} disabled={busy !== ''}>
          {busy === 'refresh' ? '检查中…' : '立即检查'}
        </button>
      </section>

      <section>
        <h2>本机会话</h2>
        {!authenticated ? (
          <>
            <div className="field">
              <label htmlFor="username">用户名</label>
              <input
                id="username"
                value={username}
                spellCheck={false}
                autoComplete="off"
                onChange={(event) => setUsername(event.target.value)}
                disabled={busy === 'login'}
              />
            </div>
            <div className="field">
              <label htmlFor="password">密码</label>
              <input
                id="password"
                type="password"
                value={password}
                spellCheck={false}
                autoComplete="off"
                onChange={(event) => setPassword(event.target.value)}
                disabled={busy === 'login'}
              />
            </div>
            <button
              type="button"
              onClick={() => void handleLogin()}
              disabled={busy !== '' || username.trim() === '' || password === ''}
            >
              {busy === 'login' ? '登录中…' : '登录'}
            </button>
            {loginError ? <p className="failure">登录失败：{loginError}</p> : null}
            <p className="hint">
              登录请求由主进程调用 <code>POST /api/v1/auth/login</code>，令牌只保存在主进程并通过
              <code>safeStorage</code> 加密持久化；密码不会保存。若后端未配置
              <code>MUSICBRIDGE_LOCAL_PASSWORD</code>，登录会返回「用户名或密码不正确」，此时需在启动后端前设置
              <code>MUSICBRIDGE_LOCAL_USERNAME</code> 与 <code>MUSICBRIDGE_LOCAL_PASSWORD</code>。
            </p>
          </>
        ) : (
          <>
            <dl className="facts">
              <div>
                <dt>当前用户</dt>
                <dd>{auth?.userId ?? '—'}</dd>
              </div>
              <div>
                <dt>到期时间</dt>
                <dd>{auth?.expiresAt ? formatTime(auth.expiresAt) : '—'}</dd>
              </div>
              <div>
                <dt>剩余有效</dt>
                <dd>{formatRemaining(auth?.expiresInMs ?? null)}</dd>
              </div>
              <div>
                <dt>令牌持久化</dt>
                <dd>
                  {auth?.authenticated
                    ? auth.persistence === 'encrypted'
                      ? 'safeStorage 加密已持久化（仅主进程可读）'
                      : '内存会话模式（未写入磁盘）'
                    : '未登录'}
                </dd>
              </div>
            </dl>
            {auth?.authenticated && auth.persistence === 'memory' ? (
              <p className="warning">
                {auth.encryptionAvailable
                  ? '内存会话模式：加密会话写入磁盘失败，重启应用后需要重新登录。'
                  : '内存会话模式：当前系统 safeStorage 不可用，令牌仅保存在内存，重启应用后需要重新登录。'}
              </p>
            ) : null}
            {auth?.expiringSoon ? (
              <p className="warning">会话将在 24 小时内到期，请重新登录以继续使用。</p>
            ) : null}
            <p className="hint">会话状态：{auth?.message ?? '—'}</p>
            <div className="actions">
              <button type="button" onClick={() => void handleVerify()} disabled={busy !== ''}>
                {busy === 'verify' ? '验证中…' : '验证会话（GET /api/v1/auth/me）'}
              </button>
              <button type="button" onClick={() => void handleLogout()} disabled={busy !== ''}>
                {busy === 'logout' ? '注销中…' : '注销'}
              </button>
            </div>
            {verifyResult ? <p className="notice">{verifyResult}</p> : null}
            <p className="hint">令牌不进入渲染进程、localStorage、日志或前端配置，业务请求由主进程附加 Bearer 头转发。</p>
          </>
        )}
      </section>

      <section>
        <h2>文件导入（上传前置）</h2>
        <p className="hint">
          仅支持 MP3 / M4A / WAV / FLAC / OGG，单文件实际字节 ≤ 25 MB、时长 ≤ 5 分钟。客户端预检只做提示，
          不代表服务端已接受，也不代表「已可识别」；是否可用完全由服务端判定。
        </p>
        {!authenticated ? <p className="skipped">未登录：请先在上方「本机会话」登录后再创建授权与上传。</p> : null}
        {!backendReady ? (
          <p className="failure">
            后端未连接（{STATE_LABEL[state]}）：本地文件选择与预检仍可用，但创建授权、上传与识曲需后端就绪后操作。
          </p>
        ) : null}

        <div className="actions">
          <button
            type="button"
            onClick={() => void handleSelectClip()}
            disabled={busy !== '' || clipBusy !== ''}
          >
            {clipBusy === 'select' ? '选择中…' : '选择音频文件'}
          </button>
        </div>

        {clipSelection ? (
          <>
            <dl className="facts">
              <div>
                <dt>文件名</dt>
                <dd>{clipSelection.fileName}</dd>
              </div>
              <div>
                <dt>格式 / 扩展名</dt>
                <dd>
                  {clipSelection.format ?? '不支持'} · {clipSelection.extension || '（无）'}
                </dd>
              </div>
              <div>
                <dt>文件大小</dt>
                <dd>{formatBytes(clipSelection.sizeBytes)}（上限 25 MB）</dd>
              </div>
              <div>
                <dt>容器时长（客户端）</dt>
                <dd>
                  {clipSelection.durationMs !== null
                    ? `${clipSelection.durationMs} ms`
                    : '未能读取，将不发送 durationMs'}
                </dd>
              </div>
              <div>
                <dt>客户端预检</dt>
                <dd>{clipSelection.accepted ? '通过（仅提示，最终以服务端判定为准）' : '已拦截，不可上传'}</dd>
              </div>
            </dl>
            {clipSelection.reasons.map((reason) => (
              <p className="failure" key={reason}>
                {reason}
              </p>
            ))}
            {clipSelection.notes.map((note) => (
              <p className="warning" key={note}>
                {note}
              </p>
            ))}
          </>
        ) : (
          <p className="skipped">尚未选择文件</p>
        )}

        <div className="field">
          <label htmlFor="retention-days">保留天数</label>
          <input
            id="retention-days"
            type="number"
            min={1}
            max={365}
            value={retentionDays}
            onChange={(event) => setRetentionDays(event.target.value)}
            disabled={!authenticated || clipBusy !== ''}
          />
          <button
            type="button"
            onClick={() => void handleCreateConsent()}
            disabled={!canCreateConsent({ backendReady, authenticated }, busy !== '', clipBusy !== '')}
          >
            {clipBusy === 'consent' ? '创建中…' : '创建上传授权（RAW_AUDIO）'}
          </button>
        </div>

        {consent ? (
          <dl className="facts">
            <div>
              <dt>授权 ID</dt>
              <dd>{consent.id}</dd>
            </div>
            <div>
              <dt>scope</dt>
              <dd>{consent.scope}</dd>
            </div>
            <div>
              <dt>授权有效期</dt>
              <dd>{consent.expiresAt ? formatTime(consent.expiresAt) : '未设置到期时间（撤销前有效）'}</dd>
            </div>
            <div>
              <dt>保留天数</dt>
              <dd>{consent.retentionDays} 天</dd>
            </div>
            <div>
              <dt>状态</dt>
              <dd>{consent.active ? '有效' : '不可用'}</dd>
            </div>
          </dl>
        ) : (
          <p className="skipped">尚未创建有效授权，不满足上传前置条件。</p>
        )}

        <div className="actions">
          <button
            type="button"
            onClick={() => void handleUploadClip()}
            disabled={
              !canUpload({
                backendReady,
                authenticated,
                busy: busy !== '',
                clipBusy: clipBusy !== '',
                consentActive: consent?.active === true,
                selectionAccepted: clipSelection?.accepted === true
              })
            }
          >
            {clipBusy === 'upload' ? '上传中…' : '上传（POST /api/v1/clips）'}
          </button>
        </div>

        {clipResult ? (
          <dl className="facts">
            <div>
              <dt>clipId</dt>
              <dd>{clipResult.clipId}</dd>
            </div>
            <div>
              <dt>格式 / 类型</dt>
              <dd>
                {clipResult.format} · {clipResult.contentType}
              </dd>
            </div>
            <div>
              <dt>大小</dt>
              <dd>{formatBytes(clipResult.sizeBytes)}</dd>
            </div>
            <div>
              <dt>服务端实测时长</dt>
              <dd>{clipResult.durationMs} ms</dd>
            </div>
            <div>
              <dt>到期时间</dt>
              <dd>{clipResult.expiresAt ? formatTime(clipResult.expiresAt) : '—'}</dd>
            </div>
            <div>
              <dt>状态</dt>
              <dd>{clipResult.status}</dd>
            </div>
          </dl>
        ) : null}

        {clipError ? <p className="failure">{clipError}</p> : null}
        <p className="hint">
          文件路径与令牌只保留在主进程；上传由主进程以 multipart/form-data 转发并附加 Bearer 头，
          `durationMs` 为可选的容器时长提示，读取失败时不传。若后端尚未提供该接口，界面会如实提示「未上传」。
        </p>
      </section>

      <section>
        <h2>识曲（Phase 1.4）</h2>
        <p className="hint">
          用上一步上传得到的 clipId 与有效 consentId 提交识曲任务，随后由渲染进程发起<b>有界轮询</b>（最多 60 次 /
          65 秒，终态或连续网络错误即停止）。真实识曲 Provider 尚未接入，本地联调结果来自 Mock Provider，
          界面会明确标注「Mock 结果」。
        </p>
        {!authenticated ? <p className="skipped">未登录：请先在上方「本机会话」登录。</p> : null}
        {!backendReady ? (
          <p className="failure">
            后端未连接（{STATE_LABEL[state]}）：识曲提交与任务查询入口已停用，请先启动后端并等待「已就绪」。
          </p>
        ) : null}

        <div className="field">
          <label htmlFor="recognition-clip-id">clipId</label>
          <input
            id="recognition-clip-id"
            value={recognitionClipId}
            spellCheck={false}
            onChange={(event) => setRecognitionClipId(event.target.value)}
            disabled={!authenticated || !backendReady || polling}
          />
        </div>
        <div className="field">
          <label htmlFor="recognition-consent-id">consentId</label>
          <input
            id="recognition-consent-id"
            value={recognitionConsentId}
            spellCheck={false}
            onChange={(event) => setRecognitionConsentId(event.target.value)}
            disabled={!authenticated || !backendReady || polling}
          />
        </div>
        <div className="actions">
          <button
            type="button"
            onClick={() => void handleSubmitRecognition()}
            disabled={
              !canSubmitRecognition({
                backendReady,
                authenticated,
                submitting: recognitionSubmitting,
                polling,
                clipId: recognitionClipId,
                consentId: recognitionConsentId
              })
            }
          >
            {recognitionSubmitting ? '提交中…' : '提交识曲（POST /api/v1/recognitions）'}
          </button>
        </div>

        <div className="field">
          <label htmlFor="recognition-task-id">任务 ID</label>
          <input
            id="recognition-task-id"
            value={taskIdInput}
            spellCheck={false}
            placeholder="recognitionId"
            onChange={(event) => setTaskIdInput(event.target.value)}
            disabled={!authenticated || !backendReady || polling}
          />
          <button
            type="button"
            onClick={() => void handleQueryTask()}
            disabled={!canQueryTask({ backendReady, authenticated }, taskIdInput, polling)}
          >
            查询已有任务
          </button>
        </div>
        <p className="hint">
          最近一次任务 ID 保存在本机 localStorage（不含令牌），刷新页面或重开应用后会自动凭它查询已有任务。
        </p>

        {recognitionSubmit ? (
          <dl className="facts">
            <div>
              <dt>本次提交</dt>
              <dd>
                {recognitionSubmit.status} · deduplicated={String(recognitionSubmit.deduplicated)} · 建议轮询{' '}
                {recognitionSubmit.pollAfterMs} ms
              </dd>
            </div>
            <div>
              <dt>任务请求时间</dt>
              <dd>{recognitionSubmit.requestedAt ? formatTime(recognitionSubmit.requestedAt) : '—'}</dd>
            </div>
            <div>
              <dt>任务到期时间</dt>
              <dd>{recognitionSubmit.expiresAt ? formatTime(recognitionSubmit.expiresAt) : '—'}</dd>
            </div>
          </dl>
        ) : null}

        {recognitionTask ? (
          <div className="probe">
            {shouldShowStaleRecognition(backendReady, recognitionTask !== null) ? (
              <p className="failure">
                后端未连接：以下是断开前的查询结果，不代表当前任务状态，也不会自动刷新。
              </p>
            ) : null}
            <h3>
              任务状态 <span className={`status-pill status-${recognitionTask.status.toLowerCase()}`}>
                {RECOGNITION_STATUS_LABEL[recognitionTask.status]}
              </span>
            </h3>
            {mockTask ? (
              <p className="failure">
                Mock 示例数据（providerId = {recognitionTask.providerId}）：以下候选是 MockRecognitionProvider
                返回的固定示例，与上传音频内容无关，<b>不是真实识曲结果</b>，不可作为识曲效果验收。
              </p>
            ) : null}
            <dl className="facts">
              <div>
                <dt>recognitionId</dt>
                <dd>{recognitionTask.recognitionId}</dd>
              </div>
              <div>
                <dt>providerId</dt>
                <dd>{recognitionTask.providerId ?? '无（无候选或缓存回退）'}</dd>
              </div>
              <div>
                <dt>inputType / 缓存</dt>
                <dd>
                  {recognitionTask.inputType} · cacheHit={String(recognitionTask.cacheHit)} · stale=
                  {String(recognitionTask.stale)}
                </dd>
              </div>
              <div>
                <dt>外部调用 / 切换</dt>
                <dd>
                  {recognitionTask.externalCalls} / {recognitionTask.switches}
                </dd>
              </div>
              <div>
                <dt>请求 / 开始 / 结束</dt>
                <dd>
                  {recognitionTask.requestedAt ? formatTime(recognitionTask.requestedAt) : '—'} ·{' '}
                  {recognitionTask.startedAt ? formatTime(recognitionTask.startedAt) : '—'} ·{' '}
                  {recognitionTask.finishedAt ? formatTime(recognitionTask.finishedAt) : '—'}
                </dd>
              </div>
            </dl>

            {polling ? (
              <p className="skipped">
                处理中… 已发起第 {pollProgress} 次查询（上限 {POLL_MAX_ATTEMPTS} 次 /{' '}
                {POLL_MAX_DURATION_MS / 1000} 秒）
                <button type="button" className="inline-button" onClick={handleStopPolling}>
                  停止轮询
                </button>
              </p>
            ) : null}

            {recognitionTask.status === 'NO_MATCH' ? (
              <p className="skipped">
                无匹配：Provider 未返回任何候选。这是终态而非错误（error 为空），10 分钟后可重新提交识别。
              </p>
            ) : null}

            {recognitionTask.status === 'FAILED' || recognitionTask.status === 'CANCELLED' ? (
              recognitionTask.error ? (
                <p className="failure">
                  任务失败：{recognitionTask.error.code} · {recognitionTask.error.message}
                  {recognitionTask.error.retryable ? '（可重试）' : '（不可重试）'}
                </p>
              ) : (
                <p className="failure">任务已结束：{RECOGNITION_STATUS_LABEL[recognitionTask.status]}，无错误详情。</p>
              )
            ) : null}

            {recognitionTask.status === 'SUCCEEDED' ? (
              recognitionTask.candidates.length === 0 ? (
                <p className="warning">任务为 SUCCEEDED 但未返回候选，数据异常，已按原样展示，不做补造。</p>
              ) : (
                <div className="candidates">
                  <h4>候选结果（{recognitionTask.candidates.length}）</h4>
                  {recognitionTask.candidates.map((candidate) => (
                    <label
                      key={candidate.candidateId}
                      className={`candidate${
                        selectedCandidateId === candidate.candidateId ? ' candidate-selected' : ''
                      }`}
                    >
                      <input
                        type="radio"
                        name="recognition-candidate"
                        checked={selectedCandidateId === candidate.candidateId}
                        onChange={() => setSelectedCandidateId(candidate.candidateId)}
                      />
                      <span className="candidate-body">
                        <span className="candidate-title">
                          {mockTask ? <span className="mock-badge">MOCK 示例</span> : null}
                          {candidate.title}
                          {candidate.recordingId ? '（已关联 Recording）' : ''}
                        </span>
                        <span className={`candidate-meta${mockTask ? ' candidate-mock-meta' : ''}`}>
                          {mockTask ? '示例数据，非真实识别 · ' : ''}艺人：
                          {candidate.artists.length > 0 ? candidate.artists.join(' / ') : '—'} · 专辑：
                          {candidate.album ?? '—'} · 时长：{formatDurationMs(candidate.durationMs)}
                        </span>
                        <span className="candidate-meta">
                          匹配度：{formatConfidence(candidate.confidence)} · 发行提示：
                          {candidate.candidateReleaseHint ?? '—'}
                        </span>
                        <span className="candidate-meta">外部标识：{formatExternalIds(candidate.externalIds)}</span>
                        <span className="candidate-meta">candidateId：{candidate.candidateId}</span>
                      </span>
                    </label>
                  ))}
                  <div className="actions">
                    <button
                      type="button"
                      onClick={() => void handleConfirmCandidate()}
                      disabled={
                        !canConfirmCandidate({
                          backendReady,
                          status: recognitionTask.status,
                          providerId: recognitionTask.providerId,
                          selectedCandidateId,
                          confirming,
                          alreadyConfirmed
                        })
                      }
                    >
                      {confirming
                        ? '确认中…'
                        : mockTask
                          ? 'Mock 结果禁止入库'
                          : alreadyConfirmed
                            ? '该候选已确认'
                            : '确认并加入曲库'}
                    </button>
                  </div>
                  {mockTask ? (
                    <p className="failure">
                      Mock 示例结果默认禁止确认入库，避免示例数据污染正式曲库；如需验证确认流程，请使用隔离测试账号或真实
                      Provider。
                    </p>
                  ) : null}
                  <p className="hint">
                    确认由主进程调用 <code>POST /api/v1/recognitions/{'{recognitionId}'}/confirm</code>；
                    确认期间按钮禁用，后端对重复确认幂等返回同一 recordingId，不会重复入库。
                  </p>
                </div>
              )
            ) : null}

            {confirmResult ? (
              <dl className="facts">
                <div>
                  <dt>确认结果</dt>
                  <dd>
                    recordingId={confirmResult.recordingId} · addedToLibrary=
                    {String(confirmResult.addedToLibrary)}
                  </dd>
                </div>
                <div>
                  <dt>确认时间</dt>
                  <dd>{confirmResult.confirmedAt ? formatTime(confirmResult.confirmedAt) : '—'}</dd>
                </div>
              </dl>
            ) : null}
          </div>
        ) : (
          <p className="skipped">尚未提交或查询识曲任务。</p>
        )}

        {recognitionNotice ? <p className="notice">{recognitionNotice}</p> : null}
        {recognitionError ? <p className="failure">{recognitionError}</p> : null}
      </section>

      <section>
        <h2>个人曲库（只读）</h2>
        <p className="hint">
          数据来自后端 <code>GET /api/v1/library/recordings</code>（按 addedAt 倒序分页）。四层实体中
          Recording / Work 必有，ReleaseTrack / Release 允许为空；前端不构造任何演示数据。
        </p>
        {!backendReady ? (
          <p className="failure">
            后端未连接（{STATE_LABEL[state]}）：曲库加载已停用；如仍有内容，均为断开前的旧结果。
          </p>
        ) : null}
        {!authenticated ? (
          <p className="skipped">未登录：请先登录。</p>
        ) : (
          <>
            <div className="actions">
              <button
                type="button"
                onClick={() => void loadLibrary(libraryPage?.page ?? 0)}
                disabled={!canRefreshLibrary({ backendReady, authenticated }, libraryLoading)}
              >
                {libraryLoading ? '加载中…' : '刷新曲库'}
              </button>
            </div>

            {libraryError ? <p className="failure">{libraryError}</p> : null}

            {libraryPage ? (
              <>
                {shouldShowStaleLibrary(backendReady, libraryPage !== null) ? (
                  <p className="failure">后端未连接：以下是断开前加载的旧数据，不代表当前曲库状态。</p>
                ) : null}
                <p className="hint">
                  共 {libraryPage.totalElements} 条 · 第 {libraryPage.page + 1} /{' '}
                  {Math.max(libraryPage.totalPages, 1)} 页 · 每页 {libraryPage.size}
                </p>
                {libraryPage.items.length === 0 ? (
                  <p className="skipped">曲库为空：后端返回空列表（未在前端构造演示数据）。</p>
                ) : (
                  <div className="library">
                    {libraryPage.items.map((item) => (
                      <article
                        className="library-item library-card"
                        key={item.recording.recordingId}
                        role="button"
                        tabIndex={0}
                        aria-label={`查看 ${item.recording.title} 详情`}
                        onClick={() => void openLibraryDetail(item.recording.recordingId)}
                        onKeyDown={(event) => {
                          if (event.key === 'Enter' || event.key === ' ') {
                            event.preventDefault();
                            void openLibraryDetail(item.recording.recordingId);
                          }
                        }}
                      >
                        <header className="library-head">
                          <span className="library-title">{item.recording.title}</span>
                          {item.favorite ? <span className="tag">收藏</span> : null}
                          <span className="tag">{item.source ?? '来源未知'}</span>
                        </header>
                        <p className="library-artists">
                          艺人：
                          {item.recording.artists.length > 0
                            ? item.recording.artists.join(' / ')
                            : '未知艺人'}
                        </p>
                        <p className="library-album">
                          专辑：{formatAlbum(item.release)}
                          {item.release?.isLocalPlaceholder ? (
                            <span className="local-badge">本地占位</span>
                          ) : null}
                        </p>
                        <p className="hint">
                          加入时间：{item.addedAt ? formatTime(item.addedAt) : '—'} · 查看详情 ›
                        </p>
                      </article>
                    ))}
                  </div>
                )}
                <div className="actions">
                  <button
                    type="button"
                    onClick={() => void loadLibrary(libraryPage.page - 1)}
                    disabled={
                      !canRefreshLibrary({ backendReady, authenticated }, libraryLoading) ||
                      libraryPage.page <= 0
                    }
                  >
                    上一页
                  </button>
                  <button
                    type="button"
                    onClick={() => void loadLibrary(libraryPage.page + 1)}
                    disabled={
                      !canRefreshLibrary({ backendReady, authenticated }, libraryLoading) ||
                      libraryPage.page + 1 >= libraryPage.totalPages
                    }
                  >
                    下一页
                  </button>
                </div>
              </>
            ) : !libraryLoading && !libraryError ? (
              <p className="skipped">尚未加载曲库。</p>
            ) : null}
          </>
        )}
      </section>

      {libraryDetailId ? (
        <div className="detail-overlay" role="presentation" onClick={closeLibraryDetail}>
          <div
            className="detail-panel"
            role="dialog"
            aria-modal="true"
            aria-label="曲目详情"
            onClick={(event) => event.stopPropagation()}
          >
            <header className="detail-head">
              <h3>曲目详情</h3>
              <button type="button" className="detail-close" onClick={closeLibraryDetail}>
                关闭
              </button>
            </header>
            {!backendReady && libraryDetail ? (
              <p className="failure">后端未连接：以下为断开前读取的详情，可能已过期。</p>
            ) : null}
            {libraryDetailLoading ? <p className="skipped">详情加载中…</p> : null}
            {libraryDetailError ? <p className="failure">{libraryDetailError}</p> : null}
            {libraryDetail ? (
              <>
                <p className="detail-album-line">
                  专辑：<strong>{formatAlbum(libraryDetail.release)}</strong>
                  {libraryDetail.release?.isLocalPlaceholder ? (
                    <span className="local-badge">本地占位</span>
                  ) : null}
                </p>
                {libraryDetail.release?.isLocalPlaceholder ? (
                  <p className="hint">该专辑为本地占位发行，仅由识别候选推导，未经外部权威核实。</p>
                ) : null}
                <dl className="facts detail-facts">
                  <div>
                    <dt>Recording</dt>
                    <dd>{libraryDetail.recording.title}</dd>
                  </div>
                  <div>
                    <dt>Recording ID</dt>
                    <dd>{libraryDetail.recording.recordingId}</dd>
                  </div>
                  <div>
                    <dt>艺人</dt>
                    <dd>
                      {libraryDetail.recording.artists.length > 0
                        ? libraryDetail.recording.artists.join(' / ')
                        : '未知艺人'}
                    </dd>
                  </div>
                  <div>
                    <dt>时长</dt>
                    <dd>{formatDurationMs(libraryDetail.recording.durationMs)}</dd>
                  </div>
                  <div>
                    <dt>版本类型</dt>
                    <dd>{libraryDetail.recording.versionType || '—'}</dd>
                  </div>
                  <div>
                    <dt>外部标识</dt>
                    <dd>{formatExternalIds(libraryDetail.recording.externalIds)}</dd>
                  </div>
                  <div>
                    <dt>Work</dt>
                    <dd>
                      {libraryDetail.work.title} · {libraryDetail.work.language ?? '语言未知'}
                      {libraryDetail.work.localPlaceholder ? ' · 本地占位' : ''}
                    </dd>
                  </div>
                  <div>
                    <dt>Work ID</dt>
                    <dd>{libraryDetail.work.workId}</dd>
                  </div>
                  <div>
                    <dt>ReleaseTrack</dt>
                    <dd>
                      {libraryDetail.releaseTrack
                        ? `Disc ${libraryDetail.releaseTrack.discNumber} · Track ${libraryDetail.releaseTrack.trackNumber} · 位置 ${libraryDetail.releaseTrack.position} · ${formatDurationMs(
                            libraryDetail.releaseTrack.durationMs
                          )}`
                        : '无关联发行曲目（null）'}
                    </dd>
                  </div>
                  <div>
                    <dt>Release</dt>
                    <dd>
                      {libraryDetail.release
                        ? `${libraryDetail.release.title} · 发行日期 ${
                            libraryDetail.release.releaseDate ?? '—'
                          } · 地区 ${libraryDetail.release.country ?? '—'} · 状态 ${
                            libraryDetail.release.status ?? '—'
                          } · 介质 ${libraryDetail.release.mediumFormat ?? '—'}${
                            libraryDetail.release.isLocalPlaceholder ? ' · 本地占位发行' : ''
                          }`
                        : '无关联发行（null）'}
                    </dd>
                  </div>
                  <div>
                    <dt>加入时间</dt>
                    <dd>{libraryDetail.addedAt ? formatTime(libraryDetail.addedAt) : '—'}</dd>
                  </div>
                  <div>
                    <dt>来源 / 收藏</dt>
                    <dd>
                      {libraryDetail.source ?? '来源未知'} ·{' '}
                      {libraryDetail.favorite ? '已收藏' : '未收藏'}
                    </dd>
                  </div>
                </dl>
              </>
            ) : null}
          </div>
        </div>
      ) : null}

      <section>
        <h2>后端进程</h2>
        <dl className="facts">
          <div>
            <dt>进程归属</dt>
            <dd>{status?.managedByApp ? `本应用启动（PID ${status.pid ?? '未知'}）` : '非本应用启动'}</dd>
          </div>
          <div>
            <dt>进程状态</dt>
            <dd>{STATE_LABEL[state]}</dd>
          </div>
        </dl>
        <div className="actions">
          <button type="button" onClick={() => void handleStart()} disabled={busy !== '' || state === 'STARTING'}>
            {busy === 'start' ? '启动中…' : '启动本机后端'}
          </button>
          <button type="button" onClick={() => void handleStop()} disabled={busy !== '' || !status?.managedByApp}>
            {busy === 'stop' ? '停止中…' : '停止后端'}
          </button>
          <button type="button" onClick={() => void handleCapture()} disabled={busy !== ''}>
            {busy === 'capture' ? '截图中…' : '保存窗口截图'}
          </button>
        </div>
        <p className="hint">
          手动启动指引：在 <code>musicbridge-backend</code> 目录设置 <code>MB_SERVER_PORT</code>、
          <code>MYSQL_USER</code>、<code>MYSQL_PASSWORD</code>、<code>MUSICBRIDGE_LOCAL_USERNAME</code>、
          <code>MUSICBRIDGE_LOCAL_PASSWORD</code> 后执行 <code>.\mvnw.cmd spring-boot:run</code>。应用内启动读取本地未跟踪配置{' '}
          <code>.local/backend.env.json</code>。
        </p>
      </section>

      <footer>
        {notice ? <p className="notice">{notice}</p> : null}
        {evidenceFile ? <p className="notice">{evidenceFile}</p> : null}
        <p>
          证据目录：<code>{evidenceDir || '加载中…'}</code>
        </p>
        <p>
          Electron {window.musicbridge.versions.electron} · Node {window.musicbridge.versions.node} · Chromium{' '}
          {window.musicbridge.versions.chrome}
        </p>
      </footer>
    </main>
  );
}
