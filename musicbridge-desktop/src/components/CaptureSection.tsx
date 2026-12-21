import type { AppInfo, CaptureStatus, RecognizerAvailability, RuntimeStatus } from '../types';
import { formatElapsed, STATE_LABEL } from '../lib/format';

export interface CaptureSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  capture: CaptureStatus | null;
  appInfo: AppInfo | null;
  recognizer: RecognizerAvailability | null;
  onOpenPanel: () => void;
  onRefreshRecognizer: () => void;
}

/** 悬浮面板与系统音频采集（M1）：只读状态 + 打开面板入口 */
export function CaptureSection(props: CaptureSectionProps): JSX.Element {
  const { authenticated, backendReady, state, capture, appInfo, recognizer, onOpenPanel, onRefreshRecognizer } = props;
  const captureState = capture?.state ?? 'IDLE';
  return (
    <section>
      <h2>悬浮面板与系统音频采集（M1）</h2>
      <p className="hint">
        采集在主进程执行：隐藏的采集窗口用 Electron loopback 拿到系统正在播放的声音，攒满 10 秒切成 WAV，
        再复用既有 <code>/api/v1/clips</code> 上传与 <code>/api/v1/recognitions</code> 提交（后端零改动）。
        渲染进程只能通过白名单 IPC 读取状态。
      </p>
      <dl className="facts">
        <div>
          <dt>呼出快捷键</dt>
          <dd>
            {appInfo
              ? `${appInfo.captureShortcut}（${appInfo.captureShortcutRegistered ? '已注册' : '注册失败，请用托盘打开'}）`
              : '读取中…'}
          </dd>
        </div>
        <div>
          <dt>面板状态</dt>
          <dd>{appInfo?.panelVisible ? '正在显示（置顶）' : '已隐藏'}</dd>
        </div>
        <div>
          <dt>采集状态</dt>
          <dd>
            {capture
              ? `${capture.message}${capture.elapsedMs > 0 ? ` · ${formatElapsed(capture.elapsedMs)}` : ''}`
              : '读取中…'}
          </dd>
        </div>
        <div>
          <dt>采集授权</dt>
          <dd>{capture?.consentGranted ? '已授权（本机记录）' : '未授权：不会自动采集'}</dd>
        </div>
        <div>
          <dt>后端</dt>
          <dd>{STATE_LABEL[state]}</dd>
        </div>
      </dl>

      {!capture?.consentGranted ? (
        <p className="warning">未授权：面板中必须勾选同意后才能开始采集；隐藏面板或撤销授权会立即停止采集。</p>
      ) : null}
      {!authenticated ? <p className="skipped">未登录：采集片段需要上传与识别，请先登录。</p> : null}
      {!backendReady ? (
        <p className="failure">后端未就绪（{STATE_LABEL[state]}）：采集入口会被拒绝，请等待「已就绪」。</p>
      ) : null}

      {recognizer ? (
        recognizer.status === 'READY' ? (
          <p className="notice">{recognizer.message}</p>
        ) : recognizer.status === 'NO_KEY' ? (
          <p className="failure">
            <strong>未配置识别密钥，无法进行真实识别</strong>：{recognizer.message}
            <br />
            采集与上传仍属技术验证；后端的 Mock Provider 会直接返回示例候选，界面会明确标注
            「Mock（非真实识别）」，不作为识曲结论。
          </p>
        ) : (
          <p className="warning">{recognizer.message}</p>
        )
      ) : authenticated && backendReady ? (
        <p className="skipped">正在读取识别 Provider 状态…</p>
      ) : null}

      {capture?.clip ? (
        <dl className="facts">
          <div>
            <dt>最近片段</dt>
            <dd>
              clipId={capture.clip.clipId} · 服务端 {capture.clip.durationMs} ms · 本地容器{' '}
              {capture.clip.localDurationMs ?? '—'} ms · {capture.clip.format}
            </dd>
          </div>
          <div>
            <dt>识曲任务</dt>
            <dd>
              {capture.recognition
                ? `${capture.recognition.recognitionId} · ${capture.recognition.status}${
                    capture.recognition.mockProvider ? ' · Mock（非真实识别）' : ''
                  }${capture.recognition.errorCode ? ` · ${capture.recognition.errorCode}` : ''}`
                : '尚未提交'}
            </dd>
          </div>
        </dl>
      ) : null}
      {capture?.error ? (
        <p className="failure">
          {capture.error.kind} · {capture.error.message}
        </p>
      ) : null}

      <div className="actions">
        <button type="button" onClick={() => onOpenPanel()}>
          打开悬浮面板
        </button>
        <button
          type="button"
          onClick={() => onRefreshRecognizer()}
          disabled={!authenticated || !backendReady}
        >
          重新检查识别密钥
        </button>
      </div>
      <p className="hint">采集状态：{captureState === 'IDLE' ? '未监听 / 已停止' : captureState} · M1 不含播放器、歌词与下载。</p>
    </section>
  );
}
