export interface DisplayError {
  kind?: string;
  code?: string;
  message: string;
  retryable?: boolean;
  details?: Record<string, unknown>;
  source?: string | null;
  timestamp?: string | null;
}

interface NormalizedError {
  code: string;
  message: string;
  retryable: boolean;
  details: Record<string, unknown>;
  source: string | null;
  timestamp: string | null;
}

export function normalizeDisplayError(error: DisplayError | null | undefined): NormalizedError | null {
  if (!error) {
    return null;
  }
  const code = error.code ?? error.kind;
  return {
    code: code || 'UNKNOWN_ERROR',
    message: error.message || '操作失败，请稍后重试',
    retryable: error.retryable === true,
    details: error.details ?? {},
    source: error.source ?? null,
    timestamp: error.timestamp ?? null
  };
}

export interface ErrorNoticeProps {
  error: DisplayError | null | undefined;
  prefix?: string;
  onRetry?: () => void;
  retryLabel?: string;
  retryDisabled?: boolean;
}

/**
 * M7 统一错误展示：中文说明 + 稳定错误码 + 可重试入口 + 可展开的安全诊断详情。
 */
export function ErrorNotice(props: ErrorNoticeProps): JSX.Element | null {
  const { error, prefix, onRetry, retryLabel = '重试', retryDisabled = false } = props;
  const normalized = normalizeDisplayError(error);
  if (!normalized) {
    return null;
  }
  const hasDetails = Object.keys(normalized.details).length > 0
    || normalized.source !== null || normalized.timestamp !== null;
  return (
    <div className="error-notice" role="alert">
      <p className="failure">
        {prefix ? `${prefix}：` : ''}
        {normalized.message}
        <span className="tag error-code">{normalized.code}</span>
        <span className="tag">{normalized.retryable ? '可重试' : '不可重试'}</span>
      </p>
      {normalized.retryable && Boolean(onRetry) ? (
        <button type="button" disabled={retryDisabled} onClick={onRetry}>
          {retryLabel}
        </button>
      ) : null}
      {hasDetails ? (
        <details className="error-details">
          <summary>错误详情</summary>
          <dl className="facts">
            <div>
              <dt>错误代码</dt>
              <dd>{normalized.code}</dd>
            </div>
            <div>
              <dt>可重试</dt>
              <dd>{normalized.retryable ? '是' : '否'}</dd>
            </div>
            {normalized.source ? (
              <div>
                <dt>来源</dt>
                <dd>{normalized.source}</dd>
              </div>
            ) : null}
            {normalized.timestamp ? (
              <div>
                <dt>时间</dt>
                <dd>{normalized.timestamp}</dd>
              </div>
            ) : null}
            {Object.keys(normalized.details).length > 0 ? (
              <div>
                <dt>诊断信息</dt>
                <dd>{JSON.stringify(normalized.details)}</dd>
              </div>
            ) : null}
          </dl>
        </details>
      ) : null}
    </div>
  );
}
