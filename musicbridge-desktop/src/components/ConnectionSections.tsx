import type { AppConfig, RuntimeStatus } from '../types';
import { describeProbe, formatTime, STATE_LABEL } from '../lib/format';

export interface ConnectionConfigSectionProps {
  config: AppConfig | null;
  input: string;
  busy: string;
  onInputChange: (value: string) => void;
  onSave: () => void;
}

/** 连接配置：API Base URL 与生效中的探测参数 */
export function ConnectionConfigSection(props: ConnectionConfigSectionProps): JSX.Element {
  const { config, input, busy, onInputChange, onSave } = props;
  return (
    <section>
      <h2>连接配置</h2>
      <div className="field">
        <label htmlFor="api-base-url">API Base URL</label>
        <input
          id="api-base-url"
          value={input}
          spellCheck={false}
          onChange={(event) => onInputChange(event.target.value)}
          disabled={!config}
        />
        <button type="button" onClick={() => onSave()} disabled={!config || busy !== ''}>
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
  );
}

export interface BackendStatusSectionProps {
  config: AppConfig | null;
  status: RuntimeStatus | null;
  busy: string;
  onRefresh: () => void;
}

/** 后端连接状态：存活与就绪两项探测结果 */
export function BackendStatusSection(props: BackendStatusSectionProps): JSX.Element {
  const { config, status, busy, onRefresh } = props;
  const health = status?.health ?? null;
  const ready = status?.ready ?? null;
  const state = status?.state ?? 'DOWN';
  return (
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

      <button type="button" onClick={() => onRefresh()} disabled={busy !== ''}>
        {busy === 'refresh' ? '检查中…' : '立即检查'}
      </button>
    </section>
  );
}

/** 供其他区块复用的状态文案 */
export function stateLabel(status: RuntimeStatus | null): string {
  return STATE_LABEL[status?.state ?? 'DOWN'];
}
