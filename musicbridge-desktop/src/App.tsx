import { useEffect, useRef, useState } from 'react';
import type {
  AppConfig,
  AuthPublicStatus,
  CaptureStatus,
  ClipRecord,
  ClipSelection,
  ConsentRecord,
  AppInfo,
  LibraryItem,
  LibraryPage,
  WebContextView,
  RecognitionConfirmResult,
  RecognitionSubmitResult,
  RecognitionTask,
  RecognizerAvailability,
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
  shouldRestoreRecognition
} from '../electron/recognition-policy';
import {
  POLL_MAX_ATTEMPTS,
  POLL_MAX_DURATION_MS,
  POLL_MAX_NETWORK_ERRORS,
  STATE_LABEL,
  pollDelayMs,
  sleep
} from './lib/format';
import { BackendStatusSection, ConnectionConfigSection } from './components/ConnectionSections';
import { SessionSection } from './components/SessionSection';
import { ClipSection } from './components/ClipSection';
import { RecognitionSection } from './components/RecognitionSection';
import { LibrarySection } from './components/LibrarySection';
import { PlaylistSection } from './components/PlaylistSection';
import { RecognitionHistorySection } from './components/RecognitionHistorySection';
import { SettingsSection } from './components/SettingsSection';
import { LyricsViewer } from './components/LyricsViewer';
import { formatErrorText } from './lib/errors';
import { LocalMusicSection } from './components/LocalMusicSection';
import { BackendProcessSection } from './components/BackendProcessSection';
import { CaptureSection } from './components/CaptureSection';
import { WebContextSection } from './components/WebContextSection';

const LAST_RECOGNITION_KEY = 'musicbridge.lastRecognitionId';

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
  const [libraryFavoriteOnly, setLibraryFavoriteOnly] = useState(false);
  const [libraryError, setLibraryError] = useState('');
  const [libraryLoading, setLibraryLoading] = useState(false);
  const [libraryDetailId, setLibraryDetailId] = useState<string | null>(null);
  const [libraryDetail, setLibraryDetail] = useState<LibraryItem | null>(null);
  const [libraryDetailLoading, setLibraryDetailLoading] = useState(false);
  const [libraryDetailError, setLibraryDetailError] = useState('');
  const [lyricsTarget, setLyricsTarget] = useState<{
    recordingId: string;
    title: string | null;
    durationMs: number | null;
  } | null>(null);
  const [capture, setCapture] = useState<CaptureStatus | null>(null);
  const [selectedWebContextId, setSelectedWebContextId] = useState<string | null>(null);
  const [webContextRefreshKey, setWebContextRefreshKey] = useState(0);
  const [libraryContexts, setLibraryContexts] = useState<WebContextView[]>([]);
  const [appInfo, setAppInfo] = useState<AppInfo | null>(null);
  const [recognizer, setRecognizer] = useState<RecognizerAvailability | null>(null);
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

  /** 读取识别 Provider 的公开状态：用于「未配置识别密钥」的阻塞提示 */
  async function refreshRecognizer(): Promise<void> {
    try {
      setRecognizer(await window.musicbridge.getRecognizerAvailability());
    } catch (error) {
      setNotice(`读取识别 Provider 状态失败：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  useEffect(() => {
    let alive = true;
    void (async () => {
      const [captureStatus, info] = await Promise.all([
        window.musicbridge.getCaptureStatus(),
        window.musicbridge.getAppInfo()
      ]);
      if (!alive) {
        return;
      }
      setCapture(captureStatus);
      setAppInfo(info);
    })();
    const unsubscribe = window.musicbridge.onCaptureStatus((next) => {
      if (alive) {
        setCapture(next);
      }
    });
    return () => {
      alive = false;
      unsubscribe();
    };
  }, []);

  useEffect(() => {
    if (authenticated && backendReady) {
      void refreshRecognizer();
    }
  }, [authenticated, backendReady]);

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
        setLoginError(formatErrorText(outcome.error, '登录失败'));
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
        setClipError(formatErrorText(outcome.error, '创建授权失败'));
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
            : formatErrorText(outcome.error, '上传失败')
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
          formatErrorText(outcome.error, '查询任务失败')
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
                `连续 ${networkErrors} 次网络错误，已停止轮询：${formatErrorText(outcome.error, '网络错误')}`
              );
              return;
            }
          } else {
            setRecognitionError(
              formatErrorText(outcome.error, `轮询失败（HTTP ${outcome.statusCode}）`)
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
          formatErrorText(outcome.error, '提交失败')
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

  async function handleUseWebContext(contextId: string): Promise<string> {
    setSelectedWebContextId(contextId);
    try {
      const started = await window.musicbridge.startCapture();
      setCapture(started);
      if (started.state === 'ERROR' && started.error) {
        return `已选中网页上下文，但未能开始采集：${started.error.message}`;
      }
      return `已选中网页上下文并开始一次手动系统音频采集（${started.message}）。识别结果确认后会自动关联该网页上下文。`;
    } catch (error) {
      return `已选中网页上下文，但启动采集失败：${error instanceof Error ? error.message : String(error)}`;
    }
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
          formatErrorText(outcome.error, '确认失败')
        );
        return;
      }
      setConfirmResult(outcome.result);
      let contextNotice = '';
      if (selectedWebContextId) {
        const linked = await window.musicbridge.linkWebContext(selectedWebContextId, outcome.result.recordingId);
        contextNotice = linked.ok
          ? '已关联当前选中的网页上下文。'
          : `关联网页上下文失败：${formatErrorText(linked.error, '关联失败')}`;
        setWebContextRefreshKey((value) => value + 1);
      }
      setRecognitionNotice(
        (outcome.result.addedToLibrary
          ? '候选已确认并加入个人曲库；后端幂等，重复确认不会重复入库。'
          : '候选已确认（未加入曲库）。') + (contextNotice ? ` ${contextNotice}` : '')
      );
      void loadLibrary(0);
    } catch (error) {
      setRecognitionError(`确认异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setConfirming(false);
    }
  }

  async function handleLibraryModeChange(favoritesOnly: boolean): Promise<void> {
    setLibraryFavoriteOnly(favoritesOnly);
    await loadLibrary(0, favoritesOnly);
  }

  async function handleToggleFavorite(recordingId: string, favorite: boolean): Promise<void> {
    setLibraryError('');
    try {
      const outcome = await window.musicbridge.setFavorite(recordingId, favorite);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok) {
        setLibraryError(
          formatErrorText(outcome.error, '收藏操作失败')
        );
        return;
      }
      await loadLibrary(libraryFavoriteOnly ? 0 : (libraryPage?.page ?? 0));
      if (libraryDetailId === recordingId) {
        await openLibraryDetail(recordingId);
      }
    } catch (error) {
      setLibraryError(`收藏操作异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  async function loadLibrary(page: number, favoritesOnly: boolean = libraryFavoriteOnly): Promise<void> {
    if (!canRefreshLibrary({ backendReady, authenticated }, false)) {
      setLibraryError('后端未连接或未登录：曲库加载已停用，请等待后端就绪后重试。');
      return;
    }
    setLibraryLoading(true);
    setLibraryError('');
    try {
      const outcome = favoritesOnly
        ? await window.musicbridge.listFavorites(page, 20)
        : await window.musicbridge.listLibrary(page, 20);
      if (outcome.unauthorized) {
        setAuth(await window.musicbridge.getAuthStatus());
      }
      if (!outcome.ok || !outcome.page) {
        setLibraryError(
          formatErrorText(outcome.error, '曲库加载失败')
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
    setLibraryContexts([]);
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
          formatErrorText(outcome.error, '详情加载失败')
        );
        return;
      }
      setLibraryDetail(outcome.item);
      const contextOutcome = await window.musicbridge.listWebContexts(0, 20, recordingId);
      if (contextOutcome.ok && contextOutcome.page) {
        setLibraryContexts(contextOutcome.page.items);
      }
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
    setLibraryContexts([]);
  }

  async function openWebContextFromLibrary(contextId: string): Promise<void> {
    const outcome = await window.musicbridge.openWebContext(contextId);
    if (!outcome.ok) {
      setLibraryError(outcome.error ?? '打开网页失败');
    }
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

      <ConnectionConfigSection
        config={config}
        input={input}
        busy={busy}
        onInputChange={setInput}
        onSave={() => void handleSave()}
      />

      <BackendStatusSection
        config={config}
        status={status}
        busy={busy}
        onRefresh={() => void handleRefresh()}
      />

      <CaptureSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
        capture={capture}
        appInfo={appInfo}
        recognizer={recognizer}
        onOpenPanel={() => void window.musicbridge.showPanel()}
        onRefreshRecognizer={() => void refreshRecognizer()}
      />

      <SessionSection
        authenticated={authenticated}
        auth={auth}
        username={username}
        password={password}
        busy={busy}
        loginError={loginError}
        verifyResult={verifyResult}
        onUsernameChange={setUsername}
        onPasswordChange={setPassword}
        onLogin={() => void handleLogin()}
        onLogout={() => void handleLogout()}
        onVerify={() => void handleVerify()}
      />

      <ClipSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
        busy={busy}
        clipBusy={clipBusy}
        retentionDays={retentionDays}
        clipSelection={clipSelection}
        consent={consent}
        clipResult={clipResult}
        clipError={clipError}
        onRetentionDaysChange={setRetentionDays}
        onSelectClip={() => void handleSelectClip()}
        onCreateConsent={() => void handleCreateConsent()}
        onUploadClip={() => void handleUploadClip()}
      />

      <RecognitionSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
        clipId={recognitionClipId}
        consentId={recognitionConsentId}
        taskIdInput={taskIdInput}
        submitting={recognitionSubmitting}
        submit={recognitionSubmit}
        task={recognitionTask}
        error={recognitionError}
        notice={recognitionNotice}
        polling={polling}
        pollProgress={pollProgress}
        selectedCandidateId={selectedCandidateId}
        confirming={confirming}
        confirmResult={confirmResult}
        onClipIdChange={setRecognitionClipId}
        onConsentIdChange={setRecognitionConsentId}
        onTaskIdChange={setTaskIdInput}
        onSubmit={() => void handleSubmitRecognition()}
        onQueryTask={() => void handleQueryTask()}
        onStopPolling={handleStopPolling}
        onSelectCandidate={setSelectedCandidateId}
        onConfirm={() => void handleConfirmCandidate()}
      />

      <WebContextSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
        selectedContextId={selectedWebContextId}
        refreshKey={webContextRefreshKey}
        onSelectContext={setSelectedWebContextId}
        onUseContext={handleUseWebContext}
      />

      <RecognitionHistorySection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
      />

      <LibrarySection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
        page={libraryPage}
        error={libraryError}
        loading={libraryLoading}
        detailId={libraryDetailId}
        detail={libraryDetail}
        detailLoading={libraryDetailLoading}
        detailError={libraryDetailError}
        favoriteOnly={libraryFavoriteOnly}
        recordingContexts={libraryContexts}
        onOpenWebContext={(contextId) => void openWebContextFromLibrary(contextId)}
        onToggleFavorite={(recordingId, favorite) => void handleToggleFavorite(recordingId, favorite)}
        onOpenLyrics={(recordingId, title, durationMs) =>
          setLyricsTarget({ recordingId, title, durationMs })
        }
        onModeChange={(favoritesOnly) => void handleLibraryModeChange(favoritesOnly)}
        onLoadPage={(page) => void loadLibrary(page)}
        onOpenDetail={(recordingId) => void openLibraryDetail(recordingId)}
        onCloseDetail={closeLibraryDetail}
      />

      <LocalMusicSection
        authenticated={authenticated}
        backendReady={backendReady}
      />

      <PlaylistSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
      />

      <SettingsSection
        authenticated={authenticated}
        backendReady={backendReady}
        state={status?.state ?? 'DOWN'}
      />

      {lyricsTarget ? (
        <LyricsViewer
          recordingId={lyricsTarget.recordingId}
          title={lyricsTarget.title}
          durationMs={lyricsTarget.durationMs}
          onClose={() => setLyricsTarget(null)}
        />
      ) : null}

      <BackendProcessSection
        status={status}
        busy={busy}
        onStart={() => void handleStart()}
        onStop={() => void handleStop()}
        onCapture={() => void handleCapture()}
      />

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
