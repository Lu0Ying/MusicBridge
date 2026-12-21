import type { AuthPublicStatus } from '../types';
import { formatRemaining, formatTime } from '../lib/format';

export interface SessionSectionProps {
  authenticated: boolean;
  auth: AuthPublicStatus | null;
  username: string;
  password: string;
  busy: string;
  loginError: string;
  verifyResult: string;
  onUsernameChange: (value: string) => void;
  onPasswordChange: (value: string) => void;
  onLogin: () => void;
  onLogout: () => void;
  onVerify: () => void;
}

/** 本机会话：登录、令牌到期与注销 */
export function SessionSection(props: SessionSectionProps): JSX.Element {
  const {
    authenticated,
    auth,
    username,
    password,
    busy,
    loginError,
    verifyResult,
    onUsernameChange,
    onPasswordChange,
    onLogin,
    onLogout,
    onVerify
  } = props;

  return (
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
              onChange={(event) => onUsernameChange(event.target.value)}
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
              onChange={(event) => onPasswordChange(event.target.value)}
              disabled={busy === 'login'}
            />
          </div>
          <button
            type="button"
            onClick={() => onLogin()}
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
            <button type="button" onClick={() => onVerify()} disabled={busy !== ''}>
              {busy === 'verify' ? '验证中…' : '验证会话（GET /api/v1/auth/me）'}
            </button>
            <button type="button" onClick={() => onLogout()} disabled={busy !== ''}>
              {busy === 'logout' ? '注销中…' : '注销'}
            </button>
          </div>
          {verifyResult ? <p className="notice">{verifyResult}</p> : null}
          <p className="hint">令牌不进入渲染进程、localStorage、日志或前端配置，业务请求由主进程附加 Bearer 头转发。</p>
        </>
      )}
    </section>
  );
}
