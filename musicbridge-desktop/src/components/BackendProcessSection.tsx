import type { RuntimeStatus } from '../types';
import { STATE_LABEL } from '../lib/format';

export interface BackendProcessSectionProps {
  status: RuntimeStatus | null;
  busy: string;
  onStart: () => void;
  onStop: () => void;
  onCapture: () => void;
}

/** 后端进程：进程归属、启停与手动截图 */
export function BackendProcessSection(props: BackendProcessSectionProps): JSX.Element {
  const { status, busy, onStart, onStop, onCapture } = props;
  const state = status?.state ?? 'DOWN';
  return (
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
        <button type="button" onClick={() => onStart()} disabled={busy !== '' || state === 'STARTING'}>
          {busy === 'start' ? '启动中…' : '启动本机后端'}
        </button>
        <button type="button" onClick={() => onStop()} disabled={busy !== '' || !status?.managedByApp}>
          {busy === 'stop' ? '停止中…' : '停止后端'}
        </button>
        <button type="button" onClick={() => onCapture()} disabled={busy !== ''}>
          {busy === 'capture' ? '截图中…' : '保存窗口截图'}
        </button>
      </div>
      <p className="hint">
        开发环境手动启动：在 <code>musicbridge-backend</code> 目录配置 <code>MB_SERVER_PORT</code>、
        <code>MYSQL_USER</code>、<code>MYSQL_PASSWORD</code>、<code>MUSICBRIDGE_LOCAL_USERNAME</code>、
        <code>MUSICBRIDGE_LOCAL_PASSWORD</code> 后执行 <code>.\mvnw.cmd spring-boot:run</code>。应用内启动读取本地未跟踪配置{' '}
        <code>.local/backend.env.json</code>（免安装版读取 <code>%APPDATA%\MusicBridge\backend.env.json</code>，
       日志位于 <code>%APPDATA%\MusicBridge\logs</code>）。
      </p>
    </section>
  );
}
