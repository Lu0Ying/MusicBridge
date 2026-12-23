import { useCallback, useEffect, useState } from 'react';
import type { RecognitionHistoryPage, RuntimeStatus } from '../types';
import { formatTime, RECOGNITION_STATUS_LABEL, STATE_LABEL } from '../lib/format';
import { formatErrorText } from '../lib/errors';

export interface RecognitionHistorySectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
}

const STATUS_FILTERS = [
  { value: '', label: '全部状态' },
  { value: 'SUCCEEDED', label: '识别成功' },
  { value: 'NO_MATCH', label: '无匹配' },
  { value: 'FAILED', label: '失败' }
];

/** 识别历史：真实完成识别的终态记录（Mock 不会写入） */
export function RecognitionHistorySection(props: RecognitionHistorySectionProps): JSX.Element {
  const { authenticated, backendReady, state } = props;
  const [page, setPage] = useState<RecognitionHistoryPage | null>(null);
  const [statusFilter, setStatusFilter] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const load = useCallback(async (targetPage: number, status: string): Promise<void> => {
    if (!authenticated || !backendReady) {
      setError('未登录或后端未就绪：识别历史暂不可加载。');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.listRecognitionHistory(
        targetPage,
        20,
        status || null
      );
      if (!outcome.ok || !outcome.page) {
        setError(
          formatErrorText(outcome.error, '识别历史加载失败')
        );
        return;
      }
      setPage(outcome.page);
    } catch (err) {
      setError(`识别历史加载异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, [authenticated, backendReady]);

  useEffect(() => {
    if (authenticated && backendReady) {
      void load(0, statusFilter);
    }
  }, [authenticated, backendReady, statusFilter, load]);

  const statusLabel = (status: string): string =>
    RECOGNITION_STATUS_LABEL[status as keyof typeof RECOGNITION_STATUS_LABEL] ?? status;

  return (
    <section>
      <h2>识别历史</h2>
      <p className="hint">
        仅记录真实识别任务的终态（成功 / 未匹配 / 失败），独立于 24 小时任务清理；Mock 示例不会进入历史。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先登录。</p> : null}
      {!backendReady ? <p className="failure">后端未连接（{STATE_LABEL[state]}）：识别历史加载已停用。</p> : null}
      <div className="actions">
        <label className="field">
          <select
            value={statusFilter}
            disabled={!authenticated || !backendReady || loading}
            onChange={(event) => setStatusFilter(event.target.value)}
          >
            {STATUS_FILTERS.map((item) => (
              <option key={item.value} value={item.value}>
                {item.label}
              </option>
            ))}
          </select>
        </label>
        <button
          type="button"
          disabled={!authenticated || !backendReady || loading}
          onClick={() => void load(page?.page ?? 0, statusFilter)}
        >
          {loading ? '加载中…' : '刷新历史'}
        </button>
      </div>
      {error ? <p className="failure">{error}</p> : null}
      {page ? (
        <>
          <p className="hint">
            共 {page.totalElements} 条 · 第 {page.page + 1} / {Math.max(page.totalPages, 1)} 页
          </p>
          {page.items.length === 0 ? (
            <p className="skipped">暂无识别历史记录。</p>
          ) : (
            <div className="library">
              {page.items.map((item) => (
                <article className="library-item history-card" key={item.id}>
                  <header className="library-head">
                    <span className="library-title">
                      {item.title ?? (item.status === 'SUCCEEDED' ? '（无标题）' : '无歌曲信息')}
                    </span>
                    <span className={`tag status-${item.status.toLowerCase()}`}>{statusLabel(item.status)}</span>
                    {item.recordingId ? <span className="tag">已关联曲库歌曲</span> : null}
                  </header>
                  <p className="library-artists">
                    艺人：{item.artists.length > 0 ? item.artists.join(' / ') : '—'} · 专辑：{item.album ?? '—'}
                  </p>
                  <p className="hint">
                    识别时间：{formatTime(item.recognizedAt)}
                    {item.error
                      ? ` · 失败说明：${item.error.message}（${item.error.code}${item.error.retryable ? ' · 可重试' : ' · 不可重试'}）`
                      : item.errorCode ? ` · 错误码：${item.errorCode}` : ''}
                    {item.providerId ? ` · Provider：${item.providerId}` : ''}
                  </p>
                </article>
              ))}
            </div>
          )}
          <div className="actions">
            <button
              type="button"
              disabled={!authenticated || !backendReady || loading || page.page <= 0}
              onClick={() => void load(page.page - 1, statusFilter)}
            >
              上一页
            </button>
            <button
              type="button"
              disabled={!authenticated || !backendReady || loading || page.page + 1 >= page.totalPages}
              onClick={() => void load(page.page + 1, statusFilter)}
            >
              下一页
            </button>
          </div>
        </>
      ) : null}
    </section>
  );
}
