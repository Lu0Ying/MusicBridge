import { useEffect, useRef, useState } from 'react';
import type {
  AppConfig,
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
  RECOGNITION_STATUS_LABEL,
  STATE_LABEL,
  formatAlbum,
  formatLibrarySource,
  formatDurationMs,
  formatExternalIds,
  formatTime,
  pollDelayMs,
  sleep
} from './lib/format';
import { BackendStatusSection, ConnectionConfigSection } from './components/ConnectionSections';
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
import { WebContextSection } from './components/WebContextSection';
import { SongAcquisitionPanel } from './components/SongAcquisitionPanel';
import { PlayerBar, type PlayerBarHandle, type PlayerStateSnapshot } from './components/PlayerBar';

const LAST_RECOGNITION_KEY = 'musicbridge.lastRecognitionId';

type PageKey = 'home' | 'library' | 'song' | 'lyrics' | 'settings';
type LibraryTab = 'songs' | 'favorites' | 'playlists' | 'history';

const NAV_ITEMS: Array<{ key: PageKey; label: string; caption: string }> = [
  { key: 'home', label: '首页', caption: '快速识别与最近动态' },
  { key: 'library', label: '曲库', caption: '歌曲、收藏与歌单' },
  { key: 'song', label: '歌曲详情', caption: '试听、下载与歌词' },
  { key: 'lyrics', label: '歌词', caption: '同步歌词与翻译' },
  { key: 'settings', label: '设置', caption: '服务与扩展配置' }
];

const PAGE_TITLES: Record<PageKey, { title: string; subtitle: string }> = {
  home: { title: '首页', subtitle: '快速识别正在播放的音乐，继续浏览你的曲库' },
  library: { title: '曲库', subtitle: '已入库歌曲、收藏、简单歌单与识别历史' },
  song: { title: '歌曲详情', subtitle: '歌曲信息、合法来源获取、歌词与本地文件' },
  lyrics: { title: '歌词', subtitle: '原文、翻译、音译与逐行时间轴同步' },
  settings: { title: '设置', subtitle: '识别服务、翻译与 AI、浏览器扩展及本地服务状态' }
};

export default function App(): JSX.Element {
  const [config, setConfig] = useState<AppConfig | null>(null);
  const [status, setStatus] = useState<RuntimeStatus | null>(null);
  const [input, setInput] = useState('');
  const [notice, setNotice] = useState('');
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
  const [localImportBusy, setLocalImportBusy] = useState(false);
  const [libraryRemovingId, setLibraryRemovingId] = useState<string | null>(null);
  const [libraryDetailId, setLibraryDetailId] = useState<string | null>(null);
  const [libraryDetail, setLibraryDetail] = useState<LibraryItem | null>(null);
  const [libraryDetailLoading, setLibraryDetailLoading] = useState(false);
  const [libraryDetailError, setLibraryDetailError] = useState('');
  const [lyricsTarget, setLyricsTarget] = useState<{
    recordingId: string;
    title: string | null;
    durationMs: number | null;
  } | null>(null);
  const [page, setPage] = useState<PageKey>('home');
  const [libraryTab, setLibraryTab] = useState<LibraryTab>('songs');
  const playerRef = useRef<PlayerBarHandle | null>(null);
  const [playerState, setPlayerState] = useState<PlayerStateSnapshot>({
    recordingId: null,
    status: 'IDLE',
    message: ''
  });
  const [capture, setCapture] = useState<CaptureStatus | null>(null);
  const [selectedWebContextId, setSelectedWebContextId] = useState<string | null>(null);
  const [webContextRefreshKey, setWebContextRefreshKey] = useState(0);
  const [libraryContexts, setLibraryContexts] = useState<WebContextView[]>([]);
  const [appInfo, setAppInfo] = useState<AppInfo | null>(null);
  const [recognizer, setRecognizer] = useState<RecognizerAvailability | null>(null);
  const pollTokenRef = useRef(0);
  const restoredRecognitionRef = useRef(false);
  const libraryLoadedRef = useRef(false);
  // 本机单用户模式：启动即已认证，不再有登录门禁
  const authenticated = true;
  const backendReady = (status?.state ?? 'DOWN') === 'UP';

  useEffect(() => {
    let alive = true;
    const unsubscribeStatus = window.musicbridge.onStatus((next) => {
      if (alive) {
        setStatus(next);
      }
    });
    Promise.all([
      window.musicbridge.getConfig(),
      window.musicbridge.getStatus(),
      window.musicbridge.getEvidenceDir(),
      window.musicbridge.getClipSelection()
    ])
      .then(([loadedConfig, loadedStatus, dir, clipInfo]) => {
        if (!alive) {
          return;
        }
        setConfig(loadedConfig);
        setInput(loadedConfig.apiBaseUrl);
        setStatus(loadedStatus);
        setEvidenceDir(dir);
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
            setRecognitionError('当前请求被拒绝，轮询已停止。');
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

  async function handleImportLocalMusic(): Promise<void> {
    if (localImportBusy) {
      return;
    }
    setLocalImportBusy(true);
    setLibraryError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.importLocalRecording();
      if (!outcome.ok) {
        if (outcome.error) {
          setLibraryError(formatErrorText({
            kind: outcome.errorCode ?? 'LOCAL_IMPORT_FAILED',
            message: outcome.error,
            retryable: outcome.retryable
          }, '导入本地音乐失败'));
        }
        return;
      }
      if (!outcome.recordingId) {
        setLibraryError('导入成功但未返回曲库记录 ID');
        return;
      }
      setLibraryTab('songs');
      setLibraryFavoriteOnly(false);
      await loadLibrary(0, false);
      await openLibraryDetail(outcome.recordingId);
      setPage('song');
      setNotice(outcome.created
        ? '已导入本地音乐并加入曲库，歌曲信息来自文件标签（缺失项未补造）。'
        : '该本地文件已在曲库中，已打开对应歌曲。');
    } catch (error) {
      setLibraryError(`导入本地音乐异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setLocalImportBusy(false);
    }
  }

  async function handleToggleFavorite(recordingId: string, favorite: boolean): Promise<void> {
    setLibraryError('');
    try {
      const outcome = await window.musicbridge.setFavorite(recordingId, favorite);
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

  async function handleRemoveFromLibrary(recordingId: string, title: string): Promise<void> {
    if (libraryRemovingId) {
      return;
    }
    const confirmed = window.confirm(
      `确认将《${title}》从曲库删除？\n\n会从曲库、收藏及你的歌单中移除；不会删除本机音频文件。`
    );
    if (!confirmed) {
      return;
    }
    setLibraryRemovingId(recordingId);
    setLibraryError('');
    setNotice('');
    try {
      if (playerState.recordingId === recordingId) {
        playerRef.current?.stop();
      }
      const outcome = await window.musicbridge.removeFromLibrary(recordingId);
      if (!outcome.ok) {
        setLibraryError(formatErrorText(outcome.error, '从曲库删除失败'));
        return;
      }
      if (lyricsTarget?.recordingId === recordingId) {
        setLyricsTarget(null);
      }
      if (libraryDetailId === recordingId) {
        closeLibraryDetail();
        if (page === 'song') {
          setLibraryTab('songs');
          setPage('library');
        }
      }
      const currentPage = libraryPage?.page ?? 0;
      const remainingOnPage = (libraryPage?.items.length ?? 1) - 1;
      const targetPage = remainingOnPage <= 0 && currentPage > 0 ? currentPage - 1 : currentPage;
      await loadLibrary(targetPage);
      setNotice(`已将《${title}》从曲库删除；本机音频文件未被删除。`);
    } catch (error) {
      setLibraryError(`从曲库删除异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setLibraryRemovingId(null);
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

  // 悬浮面板发起「在工作台查看」时跳转到对应页面；必要时加载当前识别任务
  useEffect(() => {
    const off = window.musicbridge.onNavigate((payload) => {
      const nextPage: PageKey =
        payload.page === 'library' ? 'library'
          : payload.page === 'settings' ? 'settings'
            : payload.page === 'song' ? 'song'
              : payload.page === 'lyrics' ? 'lyrics'
                : 'home';
      if (payload.recognitionId) {
        const recognitionId = payload.recognitionId;
        setTaskIdInput(recognitionId);
        void (async () => {
          try {
            const outcome = await window.musicbridge.getRecognition(recognitionId);
            if (outcome.ok && outcome.task) {
              applyTask(outcome.task);
              const recordingId = outcome.task.candidates[0]?.recordingId;
              if (recordingId) {
                setPage('song');
                await openLibraryDetail(recordingId);
                return;
              }
            }
          } catch {
            // 无法读取识别结果时仍进入首页显示当前状态
          }
          setPage('home');
        })();
        return;
      }
      setPage(nextPage);
    });
    return off;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  function openDetailFromList(recordingId: string): void {
    setPage('song');
    void openLibraryDetail(recordingId);
  }

  function openLyricsFromAnywhere(
    recordingId: string,
    title: string | null,
    durationMs: number | null
  ): void {
    setLyricsTarget({ recordingId, title, durationMs });
    setPage('lyrics');
  }

  function switchLibraryTab(tab: LibraryTab): void {
    setLibraryTab(tab);
    if (tab === 'songs' && libraryFavoriteOnly) {
      void handleLibraryModeChange(false);
    } else if (tab === 'favorites' && !libraryFavoriteOnly) {
      void handleLibraryModeChange(true);
    }
  }

  function showPanel(): void {
    void window.musicbridge.showPanel();
  }

  function quitApplication(): void {
    void window.musicbridge.quitApp();
  }

  function handlePlayTrack(track: { recordingId: string; title: string; artists: string[] }): void {
    playerRef.current?.playTrack(track);
  }

  const state = status?.state ?? 'DOWN';
  const mockTask = recognitionTask !== null && isMockProvider(recognitionTask.providerId);
  const alreadyConfirmed =
    confirmResult !== null && selectedCandidateId !== null && confirmResult.candidateId === selectedCandidateId;

  const recognizerReady = recognizer?.status === 'READY';
  const recognizerNoKey = recognizer?.status === 'NO_KEY';
  const captureState = capture?.state ?? 'IDLE';
  const captureRecognition = capture?.recognition ?? null;
  const homeCandidates = recognitionTask?.candidates ?? [];
  const homeSelectedCandidate =
    homeCandidates.find((candidate) => candidate.candidateId === selectedCandidateId)
    ?? homeCandidates[0]
    ?? null;
  const homeDisplayTitle =
    homeSelectedCandidate?.title
    ?? captureRecognition?.candidates[0]?.title
    ?? null;
  const homeDisplayArtists =
    homeSelectedCandidate?.artists
    ?? captureRecognition?.candidates[0]?.artists
    ?? [];
  const homeDisplayAlbum =
    homeSelectedCandidate?.album
    ?? captureRecognition?.candidates[0]?.album
    ?? null;
  const homeStatusLabel = recognitionTask
    ? RECOGNITION_STATUS_LABEL[recognitionTask.status]
    : captureRecognition
      ? (RECOGNITION_STATUS_LABEL[captureRecognition.status as keyof typeof RECOGNITION_STATUS_LABEL] ?? captureRecognition.status)
      : capture && captureState !== 'IDLE'
        ? capture.message
        : '等待开始';
  const recentSongs = libraryPage?.items.slice(0, 4) ?? [];
  const shortcutParts = (appInfo?.captureShortcut ?? 'Control+Shift+M').split('+');

  return (
    <>
      <div className="shell">
        <aside className="sidebar">
          <div className="spine-band" aria-hidden="true">
            <span>MusicBridge · C–60 · Local Tape</span>
          </div>
          <div className="side-body">
            <div className="brand">
              <span className="brand-badge">Side A · 2026</span>
              <div className="brand-title">Music<span>Bridge</span></div>
              <span className="brand-sub">Summer Listening Tape</span>
            </div>

            <nav className="side-nav" aria-label="主导航">
              {NAV_ITEMS.map((item, index) => (
                <button
                  key={item.key}
                  type="button"
                  className={`nav-item${page === item.key ? ' active' : ''}`}
                  aria-current={page === item.key ? 'page' : undefined}
                  onClick={() => setPage(item.key)}
                >
                  <span className="nav-idx">A{index + 1}</span>
                  <span className="nav-label">
                    <strong>{item.label}</strong>
                    <small>{item.caption}</small>
                  </span>
                </button>
              ))}
            </nav>

            <div className="side-bottom">
              <button type="button" className="capture-entry" onClick={showPanel}>
                <span className="capture-entry-icon" aria-hidden="true">REC</span>
                <span>
                  <strong>快速识别</strong>
                  <small>呼出悬浮识别面板</small>
                </span>
              </button>
              <div className="side-status">
                <div className={`backend-indicator state-${state.toLowerCase()}`}>
                  <span className="status-dot" aria-hidden="true" />
                  <span>{backendReady ? '本地服务已就绪' : STATE_LABEL[state]}</span>
                </div>
                <button type="button" className="link" onClick={() => void handleRefresh()} disabled={busy !== ''}>
                  {busy === 'refresh' ? '检查中…' : '检查连接'}
                </button>
              </div>
              <button type="button" className="quit-button" onClick={quitApplication}>
                退出 MusicBridge
              </button>
              <div className="tape-info">
                Type I / Normal bias<br />
                44.1 kHz · 本地录制<br />
                No cloud · no account
              </div>
            </div>
          </div>
        </aside>

        <main className="workspace">
          <header className="topbar">
            <div className="topbar-title">
              <span className="stamp">☆ Local listening club <b>·</b> {PAGE_TITLES[page].title} <b>·</b> Side A</span>
              <h1>{PAGE_TITLES[page].title}</h1>
              <p>{PAGE_TITLES[page].subtitle}</p>
            </div>
            <div className="topbar-actions">
              <span className={`onair state-${state.toLowerCase()}`}>
                <i aria-hidden="true" />
                {backendReady ? 'ON AIR · 本地服务在线' : STATE_LABEL[state]}
              </span>
              <button type="button" className="primary-pill" onClick={showPanel}>
                快速识别 →
              </button>
            </div>
          </header>

          <div className="content-scroll">
            {notice || evidenceFile ? (
              <p className="notice page-notice">{notice || evidenceFile}</p>
            ) : null}

            {page === 'home' ? (
              <div className="page home-page">
                <section className="hero-card">
                  <div className="hero-copy">
                    <span className="eyebrow">Side A — 01 / 快速识别</span>
                    <h2>
                      听见<br />
                      <span className="hero-blue">正在播放的歌</span>
                      <span className="hero-outline">。</span>
                    </h2>
                    <p>
                      用十秒系统声音识别正在播放的音乐，把封面、艺人、歌词和合法下载来源都收进你的本地曲库。
                      不录制整段视频，也不会持续录音。
                    </p>
                    <div className="hero-actions">
                      <button type="button" className="primary-pill large" onClick={showPanel}>
                        ▶ 快速开始识别
                      </button>
                      <button
                        type="button"
                        className="ghost-button"
                        onClick={() => {
                          setLibraryTab('songs');
                          setPage('library');
                        }}
                      >
                        浏览曲库
                      </button>
                    </div>
                    <div className="shortcut">
                      {shortcutParts.map((part, index) => (
                        <span key={`${part}-${index}`} className="shortcut-part">
                          {index > 0 ? <span>+</span> : null}
                          <kbd>{part}</kbd>
                        </span>
                      ))}
                      <span>呼出 / 隐藏悬浮面板</span>
                    </div>
                  </div>

                  <figure className="poster-stage">
                    <div className="poster-back" aria-hidden="true" />
                    <div className="poster" aria-label="MusicBridge 磁带封面">
                      <svg viewBox="0 0 400 400" role="img" aria-hidden="true">
                        <rect width="400" height="400" fill="#F5EEDF" />
                        <rect x="0" y="0" width="400" height="120" fill="#2757D6" />
                        <circle cx="292" cy="142" r="86" fill="#E65033" />
                        <path d="M0 250 C62 210 108 256 172 230 C240 202 290 244 400 196 L400 400 L0 400 Z" fill="#2757D6" />
                        <path d="M0 292 C76 262 132 296 200 276 C274 254 326 286 400 252 L400 400 L0 400 Z" fill="#1C2430" />
                        <path d="M0 334 C84 306 150 334 224 318 C292 302 344 324 400 302 L400 400 L0 400 Z" fill="#F5EEDF" />
                        <g fill="none" stroke="#F5EEDF" strokeWidth="2" opacity=".55">
                          <circle cx="292" cy="142" r="60" />
                          <circle cx="292" cy="142" r="36" />
                        </g>
                        <text x="28" y="66" fontFamily="Century Gothic, Trebuchet MS, Microsoft YaHei, sans-serif" fontSize="34" fontWeight="700" fill="#F5EEDF">
                          {homeDisplayTitle ? homeDisplayTitle.slice(0, 6) : 'MusicBridge'}
                        </text>
                        <text x="30" y="95" fontFamily="Consolas, monospace" fontSize="10" letterSpacing="1.6" fill="#DCE5FF">
                          {homeDisplayTitle
                            ? `${(homeDisplayArtists.join(' / ') || '未知艺人').slice(0, 18)}${homeDisplayAlbum ? ` · ${homeDisplayAlbum}` : ''}`.slice(0, 34)
                            : 'LOCAL LISTENING TAPE'}
                        </text>
                        <text x="370" y="358" fontFamily="Consolas, monospace" fontSize="10" letterSpacing="1.5" fill="#1C2430" textAnchor="end">
                          SIDE A / TRACK 01 / 10 SEC
                        </text>
                      </svg>
                    </div>
                    <figcaption className="cassette-card hero-panel">
                      <div className="cassette-top">
                        <span>Master · Local</span>
                        <span>C–60 / Type I</span>
                      </div>
                      <div className="cassette-body">
                        <span className="reel" aria-hidden="true" />
                        <div className="cassette-title">
                          <strong>{homeDisplayTitle ?? 'MusicBridge'}</strong>
                          <small>
                            {homeDisplayTitle
                              ? (homeDisplayArtists.join(' / ') || '未知艺人')
                              : '本地音乐识别'}
                          </small>
                        </div>
                        <span className="reel" aria-hidden="true" />
                      </div>
                      <div className="cassette-status">
                        <div className="hero-status-row">
                          <span className="status-label">识别服务</span>
                          <strong className={recognizerReady ? 'text-ok' : recognizerNoKey ? 'text-warn' : 'text-muted'}>
                            {recognizer?.status === 'READY'
                              ? '已就绪（AudD）'
                              : recognizer?.status === 'NO_KEY'
                                ? '未配置 AudD Token'
                                : recognizer
                                  ? '暂不可用'
                                  : '读取中…'}
                          </strong>
                        </div>
                        <div className="hero-status-row">
                          <span className="status-label">本地后端</span>
                          <strong className={backendReady ? 'text-ok' : 'text-warn'}>
                            {backendReady ? '已就绪 · 仅本机访问' : STATE_LABEL[state]}
                          </strong>
                        </div>
                        <div className="hero-status-row">
                          <span className="status-label">采集状态</span>
                          <strong>{capture?.message ?? '尚未开始'}</strong>
                        </div>
                        {recognizerNoKey ? (
                          <button type="button" className="inline-cta" onClick={() => setPage('settings')}>
                            去设置填写 AudD Token →
                          </button>
                        ) : (
                          <button type="button" className="inline-cta" onClick={showPanel}>
                            打开悬浮面板，开始一次识别 →
                          </button>
                        )}
                      </div>
                      <div className="cassette-foot">
                        <span>STEREO</span>
                        <span>MB–0001</span>
                        <span>44.1 kHz</span>
                      </div>
                    </figcaption>
                  </figure>
                </section>

                <section className="home-section">
                  <div className="section-head">
                    <h2>当前识别状态</h2>
                    <button type="button" className="link" onClick={showPanel}>
                      打开悬浮面板
                    </button>
                  </div>
                  <div className="now-card">
                    <div className="now-info">
                      <span className={`status-pill status-${(recognitionTask?.status ?? capture?.state ?? 'IDLE').toLowerCase()}`}>
                        {homeStatusLabel}
                      </span>
                      <strong className="now-title">
                        {homeDisplayTitle ?? '还没有识别结果'}
                      </strong>
                      <span className="now-meta">
                        {homeDisplayTitle
                          ? `${homeDisplayArtists.join(' / ') || '未知艺人'}${homeDisplayAlbum ? ` · ${homeDisplayAlbum}` : ''}`
                          : '点击「快速开始识别」，用悬浮面板捕获系统音频并识别歌曲。'}
                      </span>
                      {capture?.message && captureState !== 'IDLE' ? (
                        <span className="now-meta">{capture.message}</span>
                      ) : null}
                      {recognitionTask?.error ? (
                        <span className="now-error">{recognitionTask.error.message}</span>
                      ) : null}
                    </div>
                    <div className="now-actions">
                      {recognitionTask && recognitionTask.status === 'SUCCEEDED' && selectedCandidateId && !mockTask ? (
                        <button
                          type="button"
                          className="primary-pill"
                          disabled={confirming || alreadyConfirmed}
                          onClick={() => void handleConfirmCandidate()}
                        >
                          {alreadyConfirmed ? '已加入曲库' : confirming ? '确认中…' : '确认并加入曲库'}
                        </button>
                      ) : null}
                      {recognitionTask && homeCandidates.length > 0 ? (
                        <button
                          type="button"
                          className="ghost-button"
                          onClick={() => setPage('settings')}
                        >
                          查看识别设置
                        </button>
                      ) : (
                        <button type="button" className="ghost-button" onClick={showPanel}>
                          在面板中查看
                        </button>
                      )}
                    </div>
                  </div>
                  {recognitionTask && homeCandidates.length > 1 ? (
                    <p className="muted-text">
                      共 {homeCandidates.length} 个候选；可在下方「高级识别」中查看并确认完整结果。
                    </p>
                  ) : null}
                </section>

                <section className="home-section">
                  <div className="section-head">
                    <h2>最近加入曲库</h2>
                    <button
                      type="button"
                      className="link"
                      onClick={() => {
                        setLibraryTab('songs');
                        setPage('library');
                      }}
                    >
                      全部曲库
                    </button>
                  </div>
                  {recentSongs.length > 0 ? (
                    <div className="track-sheet recent-sheet">
                      {recentSongs.map((item, index) => (
                        <button
                          type="button"
                          className="recent-row"
                          key={item.recording.recordingId}
                          onClick={() => openDetailFromList(item.recording.recordingId)}
                        >
                          <span className="track-side">A-{String(index + 1).padStart(2, '0')}</span>
                          <span className="track-main">
                            <span className="track-title">{item.recording.title}</span>
                            <span className="track-artists">
                              {item.recording.artists.join(' / ') || '未知艺人'}
                            </span>
                          </span>
                          <span className="track-album">{formatAlbum(item.release)}</span>
                          <span className="track-extra">{formatDurationMs(item.recording.durationMs)}</span>
                          <span className="tag">
                            {item.source === 'LOCAL_IMPORT' ? '本地导入' : '识别入库'}
                          </span>
                        </button>
                      ))}
                    </div>
                  ) : (
                    <div className="empty-state compact">
                      <div className="empty-icon" aria-hidden="true">♪</div>
                      <strong>曲库还没有歌曲</strong>
                      <p>开始一次快速识别并确认候选，或在「曲库」中导入本地音乐文件，歌曲就会出现在这里。</p>
                      <button
                        type="button"
                        className="primary-pill"
                        onClick={() => {
                          setLibraryTab('songs');
                          setPage('library');
                        }}
                      >
                        去曲库
                      </button>
                    </div>
                  )}
                </section>

                <section className="home-section">
                  <div className="section-head">
                    <h2>常用入口</h2>
                  </div>
                  <div className="entry-grid">
                    <button
                      type="button"
                      className="entry-tile"
                      onClick={() => {
                        setLibraryTab('songs');
                        setPage('library');
                      }}
                    >
                      <strong>我的曲库</strong>
                      <span>{libraryPage ? `共 ${libraryPage.totalElements} 首歌曲` : '查看已入库歌曲'}</span>
                    </button>
                    <button
                      type="button"
                      className="entry-tile"
                      onClick={() => {
                        setLibraryTab('favorites');
                        setPage('library');
                      }}
                    >
                      <strong>收藏</strong>
                      <span>快速找到收藏的歌曲</span>
                    </button>
                    <button
                      type="button"
                      className="entry-tile"
                      onClick={() => {
                        setLibraryTab('playlists');
                        setPage('library');
                      }}
                    >
                      <strong>歌单</strong>
                      <span>管理简单歌单</span>
                    </button>
                    <button
                      type="button"
                      className="entry-tile"
                      onClick={() => {
                        setLibraryTab('history');
                        setPage('library');
                      }}
                    >
                      <strong>识别历史</strong>
                      <span>查看成功、无匹配与失败记录</span>
                    </button>
                    <button type="button" className="entry-tile" onClick={() => setPage('lyrics')}>
                      <strong>歌词</strong>
                      <span>同步歌词、翻译与音译</span>
                    </button>
                    <button type="button" className="entry-tile" onClick={() => setPage('settings')}>
                      <strong>设置</strong>
                      <span>识别服务与扩展连接</span>
                    </button>
                  </div>
                </section>

                <details className="advanced-box">
                  <summary>高级识别：本地音频文件 / 手动查询任务</summary>
                  <div className="advanced-body advanced-recognition">
                    <ClipSection
                      authenticated={authenticated}
                      backendReady={backendReady}
                      state={state}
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
                      state={state}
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
                  </div>
                </details>
              </div>
            ) : null}

            {page === 'library' ? (
              <div className="page library-page">
                <div className="tabs page-tabs" role="tablist" aria-label="曲库分类">
                  <button
                    type="button"
                    role="tab"
                    aria-selected={libraryTab === 'songs'}
                    className={`tab${libraryTab === 'songs' ? ' active' : ''}`}
                    onClick={() => switchLibraryTab('songs')}
                  >
                    已入库歌曲
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={libraryTab === 'favorites'}
                    className={`tab${libraryTab === 'favorites' ? ' active' : ''}`}
                    onClick={() => switchLibraryTab('favorites')}
                  >
                    收藏
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={libraryTab === 'playlists'}
                    className={`tab${libraryTab === 'playlists' ? ' active' : ''}`}
                    onClick={() => switchLibraryTab('playlists')}
                  >
                    歌单
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={libraryTab === 'history'}
                    className={`tab${libraryTab === 'history' ? ' active' : ''}`}
                    onClick={() => switchLibraryTab('history')}
                  >
                    识别历史
                  </button>
                </div>

                {libraryTab === 'songs' || libraryTab === 'favorites' ? (
                  <LibrarySection
                    authenticated={authenticated}
                    backendReady={backendReady}
                    state={state}
                    page={libraryPage}
                    error={libraryError}
                    loading={libraryLoading}
                    favoriteOnly={libraryFavoriteOnly}
                    importing={localImportBusy}
                    onImportLocal={() => void handleImportLocalMusic()}
                    onPlayTrack={handlePlayTrack}
                    playingRecordingId={playerState.recordingId}
                    playerStatus={playerState.status}
                    onToggleFavorite={(recordingId, favorite) => void handleToggleFavorite(recordingId, favorite)}
                    removingRecordingId={libraryRemovingId}
                    onRemoveFromLibrary={(recordingId, title) => void handleRemoveFromLibrary(recordingId, title)}
                    onOpenLyrics={openLyricsFromAnywhere}
                    onModeChange={(favoritesOnly) => void handleLibraryModeChange(favoritesOnly)}
                    onLoadPage={(targetPage) => void loadLibrary(targetPage)}
                    onOpenDetail={openDetailFromList}
                  />
                ) : null}

                {libraryTab === 'playlists' ? (
                  <div className="subview">
                    <PlaylistSection
                      authenticated={authenticated}
                      backendReady={backendReady}
                      state={state}
                    />
                  </div>
                ) : null}

                {libraryTab === 'history' ? (
                  <div className="subview">
                    <RecognitionHistorySection
                      authenticated={authenticated}
                      backendReady={backendReady}
                      state={state}
                    />
                  </div>
                ) : null}
              </div>
            ) : null}

            {page === 'song' ? (
              <div className="page song-page">
                {!libraryDetailId ? (
                  <div className="empty-state">
                    <div className="empty-icon" aria-hidden="true">♪</div>
                    <strong>选择一首歌曲查看详情</strong>
                    <p>从曲库或首页最近识别中选择歌曲，即可查看封面、歌曲信息、试听入口、歌词与合法来源下载。</p>
                    <button
                      type="button"
                      className="primary-pill"
                      onClick={() => {
                        setLibraryTab('songs');
                        setPage('library');
                      }}
                    >
                      去曲库选择
                    </button>
                  </div>
                ) : (
                  <>
                    {!backendReady && libraryDetail ? (
                      <p className="failure">后端未连接：以下为断开前读取的详情，可能已过期。</p>
                    ) : null}
                    {libraryDetailLoading ? <p className="skipped">歌曲详情加载中…</p> : null}
                    {libraryDetailError ? <p className="failure">{libraryDetailError}</p> : null}
                    {libraryDetail ? (
                      <>
                        <section className="song-hero">
                          <div className={`song-hero-cover cover-tone-${libraryDetail.recording.title.length % 4}`} aria-hidden="true">
                            <span>{libraryDetail.recording.title.slice(0, 1) || '♪'}</span>
                          </div>
                          <div className="song-hero-info">
                            <span className="eyebrow">已入库歌曲</span>
                            <h2>{libraryDetail.recording.title}</h2>
                            <p className="song-hero-artists">
                              {libraryDetail.recording.artists.length > 0
                                ? libraryDetail.recording.artists.join(' / ')
                                : '未知艺人'}
                            </p>
                            <p className="song-hero-album">
                              专辑 · {formatAlbum(libraryDetail.release)}
                              {libraryDetail.release?.isLocalPlaceholder ? (
                                <span className="local-badge">本地占位</span>
                              ) : null}
                            </p>
                            <div className="hero-actions">
                              <button
                                type="button"
                                className="primary-pill"
                                onClick={() =>
                                  handlePlayTrack({
                                    recordingId: libraryDetail.recording.recordingId,
                                    title: libraryDetail.recording.title,
                                    artists: libraryDetail.recording.artists
                                  })
                                }
                              >
                                {playerState.recordingId === libraryDetail.recording.recordingId
                                  && playerState.status === 'PLAYING'
                                  ? '❚❚ 暂停'
                                  : playerState.recordingId === libraryDetail.recording.recordingId
                                    && playerState.status === 'LOADING'
                                    ? '… 加载中'
                                    : playerState.recordingId === libraryDetail.recording.recordingId
                                      && playerState.status === 'PAUSED'
                                      ? '▶ 继续'
                                      : '▶ 试听'}
                              </button>
                              <button
                                type="button"
                                className="ghost-button"
                                onClick={() =>
                                  openLyricsFromAnywhere(
                                    libraryDetail.recording.recordingId,
                                    libraryDetail.recording.title,
                                    libraryDetail.recording.durationMs
                                  )
                                }
                              >
                                查看歌词
                              </button>
                              <button
                                type="button"
                                className={`ghost-button${libraryDetail.favorite ? ' is-active' : ''}`}
                                onClick={() =>
                                  void handleToggleFavorite(
                                    libraryDetail.recording.recordingId,
                                    !libraryDetail.favorite
                                  )
                                }
                              >
                                {libraryDetail.favorite ? '★ 已收藏' : '☆ 收藏'}
                              </button>
                              <button
                                type="button"
                                className="ghost-button danger"
                                disabled={libraryRemovingId === libraryDetail.recording.recordingId}
                                onClick={() =>
                                  void handleRemoveFromLibrary(
                                    libraryDetail.recording.recordingId,
                                    libraryDetail.recording.title
                                  )
                                }
                              >
                                {libraryRemovingId === libraryDetail.recording.recordingId ? '删除中…' : '删除'}
                              </button>
                            </div>
                            <p className="hero-note">
                              {libraryDetail.source === 'LOCAL_IMPORT'
                                ? '本地导入歌曲会直接播放已保存的本地音频文件；文件被移动或删除时会明确提示，可在下方重新关联本地文件。'
                                : '在线试听使用合法来源提供的 30 秒片段（需启用试听合规开关）；没有可用预览时会直接提示，不会打开监听面板。'}
                            </p>
                          </div>
                        </section>

                        <div className="song-layout">
                          <div className="song-main">
                            <SongAcquisitionPanel
                              recordingId={libraryDetail.recording.recordingId}
                              title={libraryDetail.recording.title}
                              artists={libraryDetail.recording.artists}
                              authenticated={authenticated}
                              backendReady={backendReady}
                            />
                          </div>
                          <aside className="song-side">
                            <section className="info-panel">
                              <h3>歌曲信息</h3>
                              <div className="info-list">
                                <div className="info-row">
                                  <span>时长</span>
                                  <strong>{formatDurationMs(libraryDetail.recording.durationMs)}</strong>
                                </div>
                                <div className="info-row">
                                  <span>版本</span>
                                  <strong>{libraryDetail.recording.versionType || '—'}</strong>
                                </div>
                                <div className="info-row">
                                  <span>来源</span>
                                  <strong>{formatLibrarySource(libraryDetail.source)}</strong>
                                </div>
                                <div className="info-row">
                                  <span>加入时间</span>
                                  <strong>{libraryDetail.addedAt ? formatTime(libraryDetail.addedAt) : '—'}</strong>
                                </div>
                                <div className="info-row">
                                  <span>外部标识</span>
                                  <strong className="value-wrap">{formatExternalIds(libraryDetail.recording.externalIds)}</strong>
                                </div>
                                <div className="info-row">
                                  <span>专辑信息</span>
                                  <strong>
                                    {libraryDetail.release
                                      ? `${libraryDetail.release.title}${libraryDetail.release.releaseDate ? ` · ${libraryDetail.release.releaseDate}` : ''}`
                                      : '无关联发行'}
                                  </strong>
                                </div>
                                <div className="info-row">
                                  <span>Work</span>
                                  <strong>
                                    {libraryDetail.work.title}
                                    {libraryDetail.work.language ? ` · ${libraryDetail.work.language}` : ''}
                                  </strong>
                                </div>
                              </div>
                              {libraryDetail.release?.isLocalPlaceholder ? (
                                <p className="hint">该专辑为本地占位发行，仅由识别候选推导，未经外部权威核实。</p>
                              ) : null}
                              <details className="advanced-box subtle">
                                <summary>技术标识</summary>
                                <div className="advanced-body">
                                  <div className="info-list">
                                    <div className="info-row">
                                      <span>Recording ID</span>
                                      <strong className="value-wrap">{libraryDetail.recording.recordingId}</strong>
                                    </div>
                                    <div className="info-row">
                                      <span>Work ID</span>
                                      <strong className="value-wrap">{libraryDetail.work.workId}</strong>
                                    </div>
                                  </div>
                                </div>
                              </details>
                            </section>

                            <section className="info-panel">
                              <h3>关联的网页上下文</h3>
                              {libraryContexts.length === 0 ? (
                                <p className="muted-text">该歌曲尚未关联浏览器网页上下文。</p>
                              ) : (
                                <div className="context-list">
                                  {libraryContexts.map((context) => (
                                    <div className="context-item" key={context.id}>
                                      <strong>{context.pageTitle}</strong>
                                      <span className="muted-text">{context.pageOrigin}</span>
                                      <span className="muted-text value-wrap">{context.pageUrl}</span>
                                      <button
                                        type="button"
                                        className="ghost-button small"
                                        onClick={() => void openWebContextFromLibrary(context.id)}
                                      >
                                        打开网页
                                      </button>
                                    </div>
                                  ))}
                                </div>
                              )}
                            </section>
                          </aside>
                        </div>
                      </>
                    ) : null}
                  </>
                )}
              </div>
            ) : null}

            {page === 'lyrics' ? (
              <div className="page lyrics-page-wrapper">
                {lyricsTarget ? (
                  <LyricsViewer
                    embedded
                    recordingId={lyricsTarget.recordingId}
                    title={lyricsTarget.title}
                    durationMs={lyricsTarget.durationMs}
                    onClose={() => setLyricsTarget(null)}
                  />
                ) : (
                  <div className="empty-state">
                    <div className="empty-icon" aria-hidden="true">♫</div>
                    <strong>选择一首歌曲查看歌词</strong>
                    <p>歌词页支持原文、逐行时间轴同步、翻译与音译；从歌曲详情或下方曲库歌曲中进入。</p>
                    {recentSongs.length > 0 ? (
                      <div className="lyrics-pick-list">
                        {recentSongs.map((item) => (
                          <button
                            key={item.recording.recordingId}
                            type="button"
                            className="ghost-button"
                            onClick={() =>
                              openLyricsFromAnywhere(
                                item.recording.recordingId,
                                item.recording.title,
                                item.recording.durationMs
                              )
                            }
                          >
                            {item.recording.title} · 歌词
                          </button>
                        ))}
                      </div>
                    ) : (
                      <button
                        type="button"
                        className="primary-pill"
                        onClick={() => {
                          setLibraryTab('songs');
                          setPage('library');
                        }}
                      >
                        去曲库选择歌曲
                      </button>
                    )}
                  </div>
                )}
              </div>
            ) : null}

            {page === 'settings' ? (
              <div className="page settings-page-wrapper">
                <SettingsSection
                  authenticated={authenticated}
                  backendReady={backendReady}
                  state={state}
                  extensionSlot={(
                    <WebContextSection
                      authenticated={authenticated}
                      backendReady={backendReady}
                      state={state}
                      selectedContextId={selectedWebContextId}
                      refreshKey={webContextRefreshKey}
                      onSelectContext={setSelectedWebContextId}
                      onUseContext={handleUseWebContext}
                    />
                  )}
                  localMusicSlot={(
                    <LocalMusicSection
                      authenticated={authenticated}
                      backendReady={backendReady}
                      embedded
                    />
                  )}
                  advancedSlot={(
                    <div className="advanced-settings-stack">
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
                      <BackendProcessSection
                        status={status}
                        busy={busy}
                        onStart={() => void handleStart()}
                        onStop={() => void handleStop()}
                        onCapture={() => void handleCapture()}
                      />
                    </div>
                  )}
                />
              </div>
            ) : null}
          </div>
          <PlayerBar ref={playerRef} onStateChange={setPlayerState} />
        </main>
      </div>
    </>
  );
}
