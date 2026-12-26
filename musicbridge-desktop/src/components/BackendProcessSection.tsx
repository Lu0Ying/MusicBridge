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
        推荐直接在项目根目录执行 <code>npm run dev</code>：自动检查 MySQL、启动并等待后端就绪，再拉起桌面端。
        数据库与可选第三方服务配置见 <code>musicbridge-backend/.env.example</code>（复制为 <code>.env</code> 即可），
        本机单用户模式无需登录。本应用也可在「后端进程」中自行启动/停止后端，日志写入用户数据目录的 <code>logs</code>（开发态优先写入项目 <code>evidence</code> 目录）。
      </p>
    </section>
  );
}
