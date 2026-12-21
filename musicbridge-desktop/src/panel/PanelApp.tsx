import { useCallback, useEffect, useState } from 'react';
import type {
  AppInfo,
  AuthPublicStatus,
  CaptureState,
  CaptureStatus,
  RecognizerAvailability,
  RuntimeStatus
} from '../types';
import { formatBytes, formatElapsed } from '../lib/format';
import {
  captureStartBlocker,
  describeCaptureBlocker,
  isCaptureActive
} from '../../electron/recognition-policy';

const STATE_TEXT: Record<CaptureState, string> = {
  IDLE: '未监听',
  REQUESTING: '正在建立采集会话',
  CAPTURING: '正在监听系统声音',
  UPLOADING: '片段已生成，正在上传',
  DONE: '片段已提交，等待识别',
  RECOGNIZING: '识别中…',
  SUCCEEDED: '识别完成',
  NO_MATCH: '无匹配结果',
  FAILED: '识别失败',
  TIMEOUT: '识别超时',
  ERROR: '采集失败'
};

const RECOGNITION_TEXT: Record<string, string> = {
  PENDING: '排队中',
  RUNNING: '识别中',
  SUCCEEDED: '识别成功',
  NO_MATCH: '无匹配',
  FAILED: '识别失败',
  CANCELLED: '已取消'
};

/**
 * 悬浮面板：只做「呼出 + 采集状态 + 结果」，
 * 采集会话、上传、识曲都在主进程执行，这里只经白名单 IPC 读投影后的状态。
 */
export function PanelApp(): JSX.Element {
  const [capture, setCapture] = useState<CaptureStatus | null>(null);
  const [auth, setAuth] = useState<AuthPublicStatus | null>(null);
  const [runtime, setRuntime] = useState<RuntimeStatus | null>(null);
  const [recognizer, setRecognizer] = useState<RecognizerAvailability | null>(null);
  const [appInfo, setAppInfo] = useState<AppInfo | null>(null);
  const [acknowledged, setAcknowledged] = useState(false);
  const [busy, setBusy] = useState('');
  const [localError, setLocalError] = useState('');

  const refreshRecognizer = useCallback(async () => {
    try {
      const availability = await window.musicbridge.getRecognizerAvailability();
      setRecognizer(availability);
    } catch (error) {
      setLocalError(`读取识别 Provider 状态失败：${error instanceof Error ? error.message : String(error)}`);
    }
  }, []);

  useEffect(() => {
    void (async () => {
      const [runtimeStatus, authStatus, appInfoValue, captureStatus] = await Promise.all([
        window.musicbridge.getStatus(),
        window.musicbridge.getAuthStatus(),
        window.musicbridge.getAppInfo(),
        window.musicbridge.getCaptureStatus()
      ]);
      setRuntime(runtimeStatus);
      setAuth(authStatus);
      setAppInfo(appInfoValue);
      setCapture(captureStatus);
    })();

    const offCapture = window.musicbridge.onCaptureStatus((status) => setCapture(status));
    const offAuth = window.musicbridge.onAuthStatus((status) => setAuth(status));
    const offRuntime = window.musicbridge.onStatus((status) => setRuntime(status));
    return () => {
      offCapture();
      offAuth();
      offRuntime();
    };
  }, []);

  const backendReady = runtime?.state === 'UP';
  const authenticated = auth?.authenticated === true;

  useEffect(() => {
    if (authenticated && backendReady) {
      void refreshRecognizer();
    }
  }, [authenticated, backendReady, refreshRecognizer]);

  const consentGranted = capture?.consentGranted === true;
  const capturing = capture !== null && isCaptureActive(capture.state);
  const blocker = captureStartBlocker({
    consentGranted,
    backendReady,
    authenticated,
    state: capture?.state ?? 'IDLE'
  });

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

  const state = capture?.state ?? 'IDLE';
  const recognition = capture?.recognition ?? null;
  const clip = capture?.clip ?? null;
  // Mock Provider 的「成功」只说明链路通了，不代表真实识曲成功
  const mockBlocked = recognition?.mockProvider === true;
  const stateText = mockBlocked ? '采集完成 · 识曲未真实执行（Mock）' : STATE_TEXT[state];

  return (
    <div className="panel">
      <header className="panel-head">
        <span className={`panel-dot panel-dot-${state.toLowerCase()}`} aria-hidden="true" />
        <div className="panel-title">
          <strong>MusicBridge</strong>
          <span className="panel-sub">
            {appInfo
              ? appInfo.captureShortcutRegistered
                ? `快捷键 ${appInfo.captureShortcut} 呼出/隐藏`
                : `快捷键注册失败，请用托盘打开`
              : '正在读取…'}
          </span>
        </div>
        <button
          type="button"
          className="panel-close"
          title="隐藏面板（会停止采集）"
          onClick={() => void window.musicbridge.hidePanel()}
        >
          ×
        </button>
      </header>

      <section className="card status-card">
        <div className="status-row">
          <span className={`state-text state-${state.toLowerCase()}`}>{stateText}</span>
          <span className="timer">{formatElapsed(capture?.elapsedMs ?? 0)}</span>
        </div>
        <div className="level">
          <div className="level-fill" style={{ width: `${Math.round((capture?.level ?? 0) * 100)}%` }} />
        </div>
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
            <button type="button" className="primary" disabled={busy !== '' || blocker !== null} onClick={() => void start()}>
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

      <section className="card">
        <h3>识别可用性</h3>
        {!authenticated ? (
          <p className="warn">未登录：请在工作台登录后再采集与识别。</p>
        ) : null}
        {!backendReady ? (
          <p className="warn">后端未就绪（{runtime?.state ?? 'UNKNOWN'}）：{runtime?.message ?? '等待探测'}</p>
        ) : null}
        {recognizer ? (
          recognizer.status === 'READY' ? (
            <p className="ok">{recognizer.message}</p>
          ) : recognizer.status === 'NO_KEY' ? (
            <p className="blocker">未配置识别密钥，无法进行真实识别</p>
          ) : (
            <p className="warn">{recognizer.message}</p>
          )
        ) : authenticated && backendReady ? (
          <p className="warn">正在读取识别 Provider 状态…</p>
        ) : null}
        {recognizer && recognizer.status === 'NO_KEY' ? (
          <p className="hint">
            {recognizer.message}。采集与上传属于技术验证，可继续；但后端的 Mock Provider 会直接返回示例候选，
            这里只标注为<b>非真实识别</b>，不作为识曲结论。
          </p>
        ) : null}
        <button
          type="button"
          className="link"
          disabled={!authenticated || !backendReady || busy !== ''}
          onClick={() => void refreshRecognizer()}
        >
          重新检查 Provider 配置
        </button>
        {blocker && blocker !== 'CONSENT_REQUIRED' ? (
          <p className="warn">无法开始采集：{describeCaptureBlocker(blocker)}</p>
        ) : null}
        {localError ? <p className="err">{localError}</p> : null}
      </section>

      <section className="card result-card">
        <h3>上次采集结果</h3>
        {clip ? (
          <dl className="kv">
            <div>
              <dt>clipId</dt>
              <dd>{clip.clipId}</dd>
            </div>
            <div>
              <dt>片段时长</dt>
              <dd>
                服务端 {clip.durationMs} ms / 本地容器 {clip.localDurationMs ?? '—'} ms
              </dd>
            </div>
            <div>
              <dt>格式 / 大小</dt>
              <dd>
                {clip.format} · {formatBytes(clip.sizeBytes)}
              </dd>
            </div>
            <div>
              <dt>文件名</dt>
              <dd>{clip.fileName}</dd>
            </div>
          </dl>
        ) : (
          <p className="hint">还没有上传成功的片段。</p>
        )}

        {recognition ? (
          <>
            <dl className="kv">
              <div>
                <dt>识曲任务</dt>
                <dd>{recognition.recognitionId}</dd>
              </div>
              <div>
                <dt>状态</dt>
                <dd>
                  {mockBlocked
                    ? '未真实执行（Mock，非真实识别）'
                    : (RECOGNITION_TEXT[recognition.status] ?? recognition.status)}
                  {recognition.providerId ? ` · ${recognition.providerId}` : ''}
                </dd>
              </div>
              {recognition.errorCode ? (
                <div>
                  <dt>错误</dt>
                  <dd className="err">
                    {recognition.errorCode} · {recognition.errorMessage ?? '无详情'}
                  </dd>
                </div>
              ) : null}
            </dl>
            {mockBlocked ? (
              <p className="blocker">
                未配置识别密钥，无法进行真实识别：本次候选由 {recognition?.providerId ?? 'Mock Provider'}{' '}
                返回，仅用于验证采集/上传链路。
              </p>
            ) : null}
            {recognition.candidates.length > 0 ? (
              <ul className="candidates">
                {recognition.candidates.map((candidate) => (
                  <li key={`${candidate.title}-${candidate.artists.join('-')}`}>
                    {candidate.mock ? <span className="mock">MOCK 示例（非真实识别）</span> : null}
                    <b>{candidate.title}</b> · {candidate.artists.join(' / ') || '未知艺人'}
                    {candidate.album ? ` · ${candidate.album}` : ''}
                  </li>
                ))}
              </ul>
            ) : null}
            <button
              type="button"
              className="link"
              disabled={busy !== ''}
              onClick={() => void refreshTask()}
            >
              {busy === 'task' ? '刷新中…' : '刷新任务状态'}
            </button>
          </>
        ) : null}

        {capture?.error ? (
          <p className="err">
            {capture.error.kind} · {capture.error.message}
          </p>
        ) : null}
        <p className="hint">
          临时 WAV 片段上传后即删除，后端按上传授权的保留天数保存；当前残留临时片段 {capture?.tempFilesRemaining ?? 0} 个。
        </p>
      </section>

      <footer className="panel-foot">
        <button type="button" className="link" onClick={() => void window.musicbridge.showPanel()}>
          面板置顶中
        </button>
        <span>关闭面板会停止采集</span>
      </footer>
    </div>
  );
}
