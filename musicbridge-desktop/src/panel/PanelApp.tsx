import { useCallback, useEffect, useRef, useState } from 'react';
import type {
  AppInfo,
  CoverOutcomeView,
  CaptureStatus,
  EnrichView,
  PreviewView,
  RecognizerAvailability,
  RuntimeStatus
} from '../types';
import { formatElapsed } from '../lib/format';
import { formatErrorText } from '../lib/errors';
import {
  CAPTURE_DURATION_MS,
  captureProgressPercent,
  captureStartBlocker,
  describeCaptureBlocker,
  isCaptureActive
} from '../../electron/recognition-policy';
import {
  buildTrackDisplay,
  describeResultState,
  isRetryablePreviewReason,
  previewPlaybackErrorText,
  previewReasonText,
  shouldStartEnrich,
  type BaseCandidate,
  type EnrichPhase
} from '../../electron/preview-descriptor';
import itunesStoreBadge from '../assets/itunes-store-badge-cnsc.svg';

type PreviewPhase = 'IDLE' | 'LOADING' | 'READY' | 'UNAVAILABLE' | 'FAILED';
type PlaybackPhase = 'IDLE' | 'LOADING' | 'PLAYING' | 'PAUSED' | 'ERROR';

/**
 * 悬浮面板：只做「呼出 + 采集状态 + 识别结果 + 试听」。
 *
 * 采集、上传、识曲、补全与试听都在主进程执行，这里只经白名单 IPC 读投影后的状态；
 * 面板不展示 clipId、recognitionId、Provider 名称等内部标识，这些只进日志与工作台。
 */
export function PanelApp(): JSX.Element {
  const [capture, setCapture] = useState<CaptureStatus | null>(null);
  const [runtime, setRuntime] = useState<RuntimeStatus | null>(null);
  const [recognizer, setRecognizer] = useState<RecognizerAvailability | null>(null);
  const [appInfo, setAppInfo] = useState<AppInfo | null>(null);
  const [acknowledged, setAcknowledged] = useState(false);
  const [busy, setBusy] = useState('');
  const [localError, setLocalError] = useState('');

  // 结果卡与试听状态
  const [candidateId, setCandidateId] = useState<string | null>(null);
  const [enrich, setEnrich] = useState<EnrichView | null>(null);
  const [enrichPhase, setEnrichPhase] = useState<EnrichPhase>('IDLE');
  const [cover, setCover] = useState<CoverOutcomeView | null>(null);
  const [preview, setPreview] = useState<PreviewView | null>(null);
  const [previewPhase, setPreviewPhase] = useState<PreviewPhase>('IDLE');
  const [previewError, setPreviewError] = useState('');
  const [playback, setPlayback] = useState<PlaybackPhase>('IDLE');
  const [playbackError, setPlaybackError] = useState('');
  const [storeBusy, setStoreBusy] = useState(false);
  const [storeError, setStoreError] = useState('');

  const audioRef = useRef<HTMLAudioElement | null>(null);
  /** 识别任务代次：异步响应回来时代次不一致即丢弃，防止旧请求覆盖新结果 */
  const generationRef = useRef(0);

  const refreshRecognizer = useCallback(async () => {
    try {
      const availability = await window.musicbridge.getRecognizerAvailability();
      setRecognizer(availability);
    } catch (error) {
      setLocalError(`读取识别服务状态失败：${error instanceof Error ? error.message : String(error)}`);
    }
  }, []);

  useEffect(() => {
    void (async () => {
      const [runtimeStatus, appInfoValue, captureStatus] = await Promise.all([
        window.musicbridge.getStatus(),
        window.musicbridge.getAppInfo(),
        window.musicbridge.getCaptureStatus()
      ]);
      setRuntime(runtimeStatus);
      setAppInfo(appInfoValue);
      setCapture(captureStatus);
    })();

    const offCapture = window.musicbridge.onCaptureStatus((status) => setCapture(status));
    const offRuntime = window.musicbridge.onStatus((status) => setRuntime(status));
    return () => {
      offCapture();
      offRuntime();
    };
  }, []);

  const backendReady = runtime?.state === 'UP';
  // 本机单用户模式：无需登录，固定已认证
  const authenticated = true;

  useEffect(() => {
    if (authenticated && backendReady) {
      void refreshRecognizer();
    }
  }, [authenticated, backendReady, refreshRecognizer]);

  /** 清空本地播放器：暂停、移除 src 并重新加载，确保不残留缓冲与解码资源 */
  const resetAudio = useCallback((): void => {
    const audio = audioRef.current;
    if (audio) {
      audio.pause();
      audio.removeAttribute('src');
      audio.load();
    }
    setPlayback('IDLE');
    setPlaybackError('');
  }, []);

  const stopPlayback = useCallback(
    (releaseRemote: boolean): void => {
      resetAudio();
      if (releaseRemote) {
        void window.musicbridge.stopPreview().catch(() => undefined);
      }
    },
    [resetAudio]
  );

  // 隐藏面板 / 开始录音 / 主进程主动释放：立即停播并清空试听状态，不自动恢复
  useEffect(() => {
    const off = window.musicbridge.onPreviewReleased(() => {
      const audio = audioRef.current;
      if (audio) {
        audio.pause();
        audio.removeAttribute('src');
        audio.load();
      }
      setPlayback('IDLE');
      setPlaybackError('');
      setPreview(null);
      setPreviewPhase('IDLE');
    });
    return off;
  }, []);

  useEffect(() => {
    return () => {
      audioRef.current?.pause();
    };
  }, []);

  const state = capture?.state ?? 'IDLE';
  const recognition = capture?.recognition ?? null;
  const mockBlocked = recognition?.mockProvider === true;
  const stateText = describeResultState(state, mockBlocked);
  const baseCandidate: BaseCandidate | null =
    recognition && recognition.candidates.length > 0
      ? {
          title: recognition.candidates[0].title,
          artists: recognition.candidates[0].artists,
          album: recognition.candidates[0].album,
          durationMs: null
        }
      : null;
  const track = baseCandidate ? buildTrackDisplay(baseCandidate, enrich, enrichPhase) : null;

  // 识别任务变化：作废旧请求、停播、清空补全/试听状态，然后在真实识别成功时补全资料
  useEffect(() => {
    generationRef.current += 1;
    const generation = generationRef.current;
    stopPlayback(true);
    setCandidateId(null);
    setEnrich(null);
    setEnrichPhase('IDLE');
    setCover(null);
    setPreview(null);
    setPreviewPhase('IDLE');
    setPreviewError('');
    setStoreError('');

    if (!recognition || !shouldStartEnrich(recognition.status, recognition.mockProvider)) {
      return;
    }
    const recognitionId = recognition.recognitionId;

    void (async () => {
      try {
        const task = await window.musicbridge.getRecognition(recognitionId);
        if (generation !== generationRef.current) {
          return;
        }
        const candidate = task.task?.candidates?.[0] ?? null;
        if (!candidate) {
          setEnrichPhase('IDLE');
          return;
        }
        setCandidateId(candidate.candidateId);

        setEnrichPhase('LOADING');
        const enrichOutcome = await window.musicbridge.enrichCandidate(
          recognitionId,
          candidate.candidateId
        );
        if (generation !== generationRef.current) {
          return;
        }
        if (!enrichOutcome.ok || !enrichOutcome.view) {
          // 补全失败只降级资料展示，基础识别结果保留
          setEnrich(null);
          setEnrichPhase('FAILED');
          return;
        }
        setEnrich(enrichOutcome.view);
        setEnrichPhase('READY');

        if (!enrichOutcome.view.cover.available) {
          return;
        }
        const coverOutcome = await window.musicbridge.getPreviewCover(
          recognitionId,
          candidate.candidateId,
          500
        );
        if (generation !== generationRef.current) {
          return;
        }
        setCover(coverOutcome.ok && coverOutcome.dataUrl ? coverOutcome : null);
      } catch (error) {
        if (generation !== generationRef.current) {
          return;
        }
        setEnrichPhase('FAILED');
        setLocalError(
          `读取曲目资料失败：${error instanceof Error ? error.message : String(error)}`
        );
      }
    })();
    // 依赖识别任务本身，其他状态由内部代次校验兜底
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    recognition?.recognitionId,
    recognition?.status,
    recognition?.mockProvider,
    stopPlayback
  ]);

  const startPreview = async (forceDescribe: boolean): Promise<void> => {
    if (!recognition || !candidateId) {
      return;
    }
    const generation = generationRef.current;
    const audio = audioRef.current;
    if (!audio) {
      return;
    }
    setPlaybackError('');
    setStoreError('');
    setPlayback('LOADING');

    let descriptor = forceDescribe ? null : preview;
    if (!descriptor || !descriptor.available) {
      setPreviewPhase('LOADING');
      setPreviewError('');
      const outcome = await window.musicbridge.describePreview(
        recognition.recognitionId,
        candidateId,
        forceDescribe
      );
      if (generation !== generationRef.current) {
        return;
      }
      setPreview(outcome.view);
      if (!outcome.ok || !outcome.view) {
        setPreviewPhase('FAILED');
        setPreviewError(formatErrorText(outcome.error, '试听信息获取失败'));
        setPlayback('IDLE');
        return;
      }
      descriptor = outcome.view;
      setPreviewPhase(outcome.view.available ? 'READY' : 'UNAVAILABLE');
      if (!outcome.view.available) {
        setPlayback('IDLE');
        return;
      }
    }

    const stream = await window.musicbridge.getPreviewStreamUrl(candidateId);
    if (generation !== generationRef.current) {
      return;
    }
    if (!stream.ok || !stream.url) {
      setPreviewPhase('FAILED');
      setPreviewError(stream.error ? formatErrorText(stream.error, '试听链接不可用') : '试听链接不可用，请重新获取');
      setPlayback('IDLE');
      return;
    }
    audio.src = stream.url;
    try {
      await audio.play();
    } catch {
      if (generation !== generationRef.current) {
        return;
      }
      setPlayback('ERROR');
      setPlaybackError(previewPlaybackErrorText('UNKNOWN'));
    }
  };

  const togglePreview = async (): Promise<void> => {
    const audio = audioRef.current;
    if (playback === 'PLAYING') {
      audio?.pause();
      return;
    }
    if (playback === 'PAUSED' && audio?.src) {
      try {
        await audio.play();
      } catch {
        setPlayback('ERROR');
        setPlaybackError(previewPlaybackErrorText('NETWORK'));
      }
      return;
    }
    await startPreview(false);
  };

  // 试听不可用 / 播放失败后的「重新获取」：强制重新申请描述符并换 nonce 重播
  const retryPreview = async (): Promise<void> => {
    setPreview(null);
    setPreviewPhase('IDLE');
    resetAudio();
    void window.musicbridge.stopPreview().catch(() => undefined);
    await startPreview(true);
  };

  const openStore = async (): Promise<void> => {
    if (!candidateId) {
      return;
    }
    setStoreBusy(true);
    setStoreError('');
    try {
      const outcome = await window.musicbridge.openStorePage(candidateId);
      if (!outcome.ok) {
        setStoreError(outcome.error ?? '打开商店页失败');
      }
    } catch (error) {
      setStoreError(`打开商店页失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setStoreBusy(false);
    }
  };

  const grantAndStart = async (): Promise<void> => {
    setBusy('grant');
    setLocalError('');
    try {
      await window.musicbridge.grantCaptureConsent();
      const status = await window.musicbridge.startCapture();
      setCapture(status);
      void refreshRecognizer();
    } catch (error) {
      setLocalError(`开始采集失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const start = async (): Promise<void> => {
    setBusy('start');
    setLocalError('');
    // 面板侧也先停播，主进程收到 capture:start 时同样会释放试听
    stopPlayback(true);
    try {
      setCapture(await window.musicbridge.startCapture());
      void refreshRecognizer();
    } catch (error) {
      setLocalError(`开始采集失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const stop = async (): Promise<void> => {
    setBusy('stop');
    try {
      setCapture(await window.musicbridge.stopCapture());
    } catch (error) {
      setLocalError(`停止采集失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const revoke = async (): Promise<void> => {
    setBusy('revoke');
    try {
      await window.musicbridge.revokeCaptureConsent();
      setCapture(await window.musicbridge.getCaptureStatus());
      setAcknowledged(false);
    } catch (error) {
      setLocalError(`撤销授权失败：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const refreshTask = async (): Promise<void> => {
    setBusy('task');
    try {
      setCapture(await window.musicbridge.refreshCaptureTask());
    } finally {
      setBusy('');
    }
  };

  const consentGranted = capture?.consentGranted === true;
  const capturing = capture !== null && isCaptureActive(capture.state);
  const progress = captureProgressPercent(capture?.elapsedMs);
  const inputLevel = Math.round(Math.max(0, Math.min(1, capture?.level ?? 0)) * 100);
  const blocker = captureStartBlocker({
    consentGranted,
    backendReady,
    authenticated,
    state: capture?.state ?? 'IDLE'
  });

  const previewUsable = candidateId !== null && enrichPhase !== 'LOADING';
  const previewText = ((): string => {
    if (previewPhase === 'LOADING') {
      return '正在获取试听…';
    }
    if (previewPhase === 'FAILED') {
      return previewError || '试听信息获取失败，请稍后重试';
    }
    if (preview?.available) {
      if (playback === 'PLAYING') {
        return `${preview.durationSeconds ?? 30} 秒试听片段 · 播放中`;
      }
      if (playback === 'PAUSED') {
        return `${preview.durationSeconds ?? 30} 秒试听片段 · 已暂停`;
      }
      if (playback === 'LOADING') {
        return '正在加载试听…';
      }
      return `${preview.durationSeconds ?? 30} 秒试听片段`;
    }
    if (preview && !preview.available) {
      return previewReasonText(preview.reason, preview.retryAfterSeconds, preview.error);
    }
    return '可试听 30 秒片段';
  })();

  return (
    <div className="panel">
      <header className="panel-head">
        <span className={`panel-dot panel-dot-${state.toLowerCase()}`} aria-hidden="true" />
        <div className="panel-title">
          <span className="panel-kicker">Floating panel · Side B</span>
          <strong>MusicBridge</strong>
          <span className="panel-sub">
            {appInfo
              ? appInfo.captureShortcutRegistered
                ? `快捷键 ${appInfo.captureShortcut} 呼出/隐藏`
                : '快捷键注册失败，请用托盘打开'
              : '正在读取…'}
          </span>
        </div>
        <button
          type="button"
          className="panel-close"
          title="隐藏面板（停止采集与试听，不退出应用；可用快捷键再次呼出）"
          onClick={() => void window.musicbridge.hidePanel()}
        >
          ×
        </button>
      </header>

      <section className="card status-card">
        <div className="status-row">
          <span className={`state-text state-${state.toLowerCase()}`}>{stateText}</span>
          <span className="timer">
            {formatElapsed(capture?.elapsedMs ?? 0)}
            {capturing ? ` / ${formatElapsed(CAPTURE_DURATION_MS)}` : ''}
          </span>
        </div>
        <div
          className="capture-progress"
          role="progressbar"
          aria-label="10 秒采集进度"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={progress}
        >
          <div className="capture-progress-fill" style={{ width: `${progress}%` }} />
        </div>
        <div className="level-line">输入电平 {inputLevel}%</div>
        <p className="panel-message">{capture?.message ?? '正在读取采集状态…'}</p>
        <div className="panel-actions">
          {!consentGranted ? (
            <button
              type="button"
              className="primary"
              disabled={busy !== '' || !acknowledged}
              onClick={() => void grantAndStart()}
            >
              {busy === 'grant' ? '正在开始…' : '同意并开始监听'}
            </button>
          ) : capturing ? (
            <button type="button" className="danger" disabled={busy !== ''} onClick={() => void stop()}>
              {busy === 'stop' ? '正在停止…' : '停止监听'}
            </button>
          ) : (
            <button
              type="button"
              className="primary"
              disabled={busy !== '' || blocker !== null}
              onClick={() => void start()}
            >
              {busy === 'start' ? '正在开始…' : '开始监听（10 秒）'}
            </button>
          )}
        </div>
        {consentGranted ? (
          <p className="consent-line">
            已授权采集（授权记录仅保存在本机）
            <button type="button" className="link" disabled={busy !== ''} onClick={() => void revoke()}>
              撤销授权
            </button>
          </p>
        ) : null}
      </section>

      {!consentGranted ? (
        <section className="card consent-card">
          <h3>采集授权</h3>
          <p>
            开始前需要你的明确授权：应用会采集<b>系统正在播放的声音</b>（可能包含其他应用的声音），
            截取其中 10 秒生成 WAV 片段，上传到<b>本机后端</b>用于识曲。未授权时不会自动采集；隐藏面板会立即停止采集。
          </p>
          <label className="ack">
            <input
              type="checkbox"
              checked={acknowledged}
              onChange={(event) => setAcknowledged(event.target.checked)}
            />
            我已知晓并同意采集系统播放的音频用于识曲
          </label>
        </section>
      ) : null}

      <section className="card result-card">
        <h3>识别结果</h3>

        {!recognition ? (
          <p className="hint">
            {state === 'DONE' || state === 'UPLOADING'
              ? '片段已上传，等待识别结果…'
              : '还没有识别结果，点上方按钮开始监听。'}
          </p>
        ) : null}

        {mockBlocked ? (
          <div className="mock-block">
            <span className="mock">MOCK 示例 · 非真实识别结果</span>
            <p className="hint">
              未配置识别密钥，本次候选为示例数据，只用于验证采集与上传链路，不作为识曲结论，
              也不会进入真实试听流程。
            </p>
          </div>
        ) : null}

        {recognition && !mockBlocked ? (
          <>
            {track ? (
              <div className="song">
                <div className="song-cover">
                  {cover?.dataUrl ? (
                    <img src={cover.dataUrl} alt={`${track.title} 封面`} />
                  ) : (
                    <div className="cover-placeholder" aria-label="暂无封面">
                      <span aria-hidden="true">♪</span>
                    </div>
                  )}
                </div>
                <div className="song-meta">
                  <div className="song-title" title={track.title}>
                    {track.title}
                  </div>
                  <div className="song-artist" title={track.artists.join(' / ')}>
                    {track.artists.join(' / ') || '未知艺人'}
                  </div>
                  <div className="song-sub">
                    {track.album ? <span title={track.album}>{track.album}</span> : <span className="dim">专辑未提供</span>}
                    {track.releaseYear ? <span className="year">{track.releaseYear}</span> : null}
                  </div>
                  <span className={`match match-${track.matchTone}`}>{track.matchLabel}</span>
                </div>
              </div>
            ) : (
              <p className="hint">识别成功，但候选信息为空。</p>
            )}

            {recognition.candidates.length > 1 ? (
              <p className="hint">共 {recognition.candidates.length} 个候选，面板展示最匹配的一条；完整候选请在工作台查看。</p>
            ) : null}
            <div className="panel-actions">
              <button
                type="button"
                className="primary"
                onClick={() => void window.musicbridge.openWorkbench('home', recognition.recognitionId)}
              >
                在工作台查看歌曲详情
              </button>
            </div>

            <div className="preview-row">
              <button
                type="button"
                className="preview-play"
                disabled={!previewUsable || playback === 'LOADING' || previewPhase === 'LOADING'}
                onClick={() => void togglePreview()}
              >
                {playback === 'PLAYING'
                  ? '暂停'
                  : playback === 'LOADING' || previewPhase === 'LOADING'
                    ? '加载中…'
                    : playback === 'PAUSED'
                      ? '继续'
                      : '试听'}
              </button>
              <div className="preview-meta">
                <span className="preview-text">{previewText}</span>
                {preview?.available ? (
                  <span className="preview-source">
                    {preview.source === 'ITUNES' ? '来源 iTunes' : `来源 ${preview.source ?? '未知'}`}
                    {preview.region ? ` · ${preview.region.toUpperCase()}` : ''}
                  </span>
                ) : null}
              </div>
            </div>

            {preview?.available ? (
              <div className="compliance">
                <button
                  type="button"
                  className="apple-badge"
                  disabled={storeBusy}
                  title="打开对应歌曲的 iTunes Store 页面"
                  onClick={() => void openStore()}
                >
                  <img
                    className="apple-badge-image"
                    src={itunesStoreBadge}
                    alt="在 iTunes Store 上获取"
                  />
                </button>
                <p className="compliance-text">
                  试听为 30 秒片段，由 iTunes 提供（provided courtesy of iTunes）。
                  完整收听请在 iTunes Store 对应歌曲页面查看；本应用不提供下载或保存。
                </p>
              </div>
            ) : null}

            {previewPhase === 'FAILED'
              || playback === 'ERROR'
              || (previewPhase === 'UNAVAILABLE'
                && (preview?.error ? preview.error.retryable : isRetryablePreviewReason(preview?.reason ?? null))) ? (
              <button type="button" className="link" onClick={() => void retryPreview()}>
                重新获取试听
              </button>
            ) : null}
            {enrich?.error ? <p className="hint">{enrich.error.message}（{enrich.error.code}）</p> : null}
            {(enrich?.warnings ?? []).map((warning) => (
              <p className="hint" key={warning.code}>
                {warning.message}（{warning.code}）
              </p>
            ))}
            {enrich && !enrich.cover.available && enrich.cover.error ? (
              <p className="hint">封面提示：{enrich.cover.error.message}（{enrich.cover.error.code}）</p>
            ) : null}

            {playbackError ? <p className="err">{playbackError}</p> : null}
            {storeError ? <p className="err">{storeError}</p> : null}

            <button type="button" className="link" disabled={busy !== ''} onClick={() => void refreshTask()}>
              {busy === 'task' ? '刷新中…' : '刷新识别状态'}
            </button>
          </>
        ) : null}

        {recognition && mockBlocked && recognition.candidates.length > 0 ? (
          <ul className="candidates">
            {recognition.candidates.map((candidate) => (
              <li key={`${candidate.title}-${candidate.artists.join('-')}`}>
                <b>{candidate.title}</b> · {candidate.artists.join(' / ') || '未知艺人'}
                {candidate.album ? ` · ${candidate.album}` : ''}
              </li>
            ))}
          </ul>
        ) : null}

        {capture?.error ? <p className="err">{capture.error.message}</p> : null}

        <audio
          ref={audioRef}
          className="preview-audio"
          preload="none"
          onPlaying={() => setPlayback('PLAYING')}
          onPause={() => setPlayback((prev) => (prev === 'PLAYING' ? 'PAUSED' : prev))}
          onEnded={() => {
            resetAudio();
            void window.musicbridge.stopPreview().catch(() => undefined);
          }}
          onError={() => {
            const audio = audioRef.current;
            if (!audio || !audio.src) {
              return;
            }
            setPlayback('ERROR');
            setPlaybackError(previewPlaybackErrorText('EXPIRED'));
          }}
        />

        <p className="hint">
          临时 WAV 片段上传后即删除，后端按上传授权的保留天数保存；试听音频只在内存中流式播放，不写入磁盘。
        </p>
      </section>

      <section className="card">
        <h3>识别服务</h3>
        {!backendReady ? (
          <p className="warn">后端未就绪（{runtime?.state ?? 'UNKNOWN'}）：{runtime?.message ?? '等待探测'}</p>
        ) : null}
        {recognizer ? (
          recognizer.status === 'READY' ? (
            <p className="ok">识别服务已就绪</p>
          ) : recognizer.status === 'NO_KEY' ? (
            <p className="blocker">未配置识别密钥，无法进行真实识别</p>
          ) : (
            <p className="warn">识别服务暂不可用，请在工作台检查后端配置</p>
          )
        ) : authenticated && backendReady ? (
          <p className="warn">正在读取识别服务状态…</p>
        ) : null}
        {recognizer && recognizer.status === 'NO_KEY' ? (
          <p className="hint">
            采集与上传属于技术验证，可继续；但后端会返回示例候选，这里只标注为<b>非真实识别</b>，
            不作为识曲结论，也不会进入真实试听。
          </p>
        ) : null}
        <button
          type="button"
          className="link"
          disabled={!authenticated || !backendReady || busy !== ''}
          onClick={() => void refreshRecognizer()}
        >
          重新检查识别服务
        </button>
        {blocker && blocker !== 'CONSENT_REQUIRED' ? (
          <p className="warn">无法开始采集：{describeCaptureBlocker(blocker)}</p>
        ) : null}
        {localError ? <p className="err">{localError}</p> : null}
      </section>

      <footer className="panel-foot">
        <div className="panel-foot-actions">
          <button type="button" className="link" onClick={() => void window.musicbridge.openWorkbench('home')}>
            打开工作台
          </button>
          <button type="button" className="link" onClick={() => void window.musicbridge.hidePanel()}>
            隐藏面板
          </button>
          <button
            type="button"
            className="link danger-link"
            onClick={() => void window.musicbridge.quitApp()}
          >
            退出 MusicBridge
          </button>
        </div>
        <span>隐藏面板不退出应用，可随时用快捷键呼出</span>
      </footer>
    </div>
  );
}
