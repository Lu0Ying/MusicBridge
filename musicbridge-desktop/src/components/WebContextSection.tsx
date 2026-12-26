import { useCallback, useEffect, useState } from 'react';
import type {
  ExtensionPairingView,
  RuntimeStatus,
  WebContextPage,
  WebContextView
} from '../types';
import { formatDurationMs, formatTime, STATE_LABEL } from '../lib/format';
import { formatErrorText } from '../lib/errors';

export interface WebContextSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  selectedContextId: string | null;
  refreshKey: number;
  onSelectContext: (contextId: string) => void;
  onUseContext: (contextId: string) => Promise<string>;
}

/** M8 浏览器扩展：配对令牌、网页上下文列表、关联曲目快捷收藏与辅助识别入口 */
export function WebContextSection(props: WebContextSectionProps): JSX.Element {
  const { authenticated, backendReady, state, selectedContextId, refreshKey,
    onSelectContext, onUseContext } = props;
  const ready = authenticated && backendReady;
  const [page, setPage] = useState<WebContextPage | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [pairing, setPairing] = useState<ExtensionPairingView | null>(null);
  const [apiBaseUrl, setApiBaseUrl] = useState('http://127.0.0.1:18080');
  const [pairingError, setPairingError] = useState('');
  const [pairingBusy, setPairingBusy] = useState(false);
  const [showToken, setShowToken] = useState(false);
  const [busyContextId, setBusyContextId] = useState<string | null>(null);

  const loadContexts = useCallback(async (): Promise<void> => {
    if (!ready) {
      setError('未登录或后端未就绪：网页上下文暂不可加载。');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.listWebContexts(0, 50, null);
      if (!outcome.ok || !outcome.page) {
        setError(formatErrorText(outcome.error, '网页上下文加载失败'));
        return;
      }
      setPage(outcome.page);
    } catch (err) {
      setError(`网页上下文加载异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, [ready]);

  const loadPairing = useCallback(async (): Promise<void> => {
    if (!ready) {
      setPairing(null);
      return;
    }
    setPairingError('');
    try {
      const outcome = await window.musicbridge.getExtensionPairing();
      if (!outcome.ok || !outcome.pairing) {
        setPairingError(formatErrorText(outcome.error, '读取扩展配对令牌失败'));
        return;
      }
      setPairing(outcome.pairing);
    } catch (err) {
      setPairingError(`读取扩展配对令牌异常：${err instanceof Error ? err.message : String(err)}`);
    }
  }, [ready]);

  useEffect(() => {
    if (ready) {
      void loadContexts();
    } else {
      setPage(null);
    }
  }, [ready, refreshKey, loadContexts]);

  useEffect(() => {
    if (ready) {
      void loadPairing();
    }
  }, [ready, loadPairing]);

  useEffect(() => {
    void window.musicbridge.getConfig()
      .then((config) => {
        if (config?.apiBaseUrl) {
          setApiBaseUrl(config.apiBaseUrl);
        }
      })
      .catch(() => undefined);
  }, []);

  async function regeneratePairing(): Promise<void> {
    if (!window.confirm('重置后旧令牌立即失效，需要在浏览器扩展中重新填写新令牌。确认继续？')) {
      return;
    }
    setPairingBusy(true);
    setPairingError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.regenerateExtensionPairing();
      if (!outcome.ok || !outcome.pairing) {
        setPairingError(formatErrorText(outcome.error, '重置扩展配对令牌失败'));
        return;
      }
      setPairing(outcome.pairing);
      setShowToken(true);
      setNotice('扩展配对令牌已重置，请更新浏览器扩展中的令牌。');
    } catch (err) {
      setPairingError(`重置异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setPairingBusy(false);
    }
  }

  async function copyToken(): Promise<void> {
    if (!pairing) {
      return;
    }
    try {
      await navigator.clipboard.writeText(pairing.token);
      setNotice('配对令牌已复制到剪贴板。');
    } catch {
      setNotice('自动复制失败，请手动选择令牌文本复制。');
    }
  }

  async function useContext(contextId: string): Promise<void> {
    setBusyContextId(contextId);
    setError('');
    setNotice('');
    try {
      onSelectContext(contextId);
      setNotice(await onUseContext(contextId));
    } catch (err) {
      setError(`启动识别流程失败：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusyContextId(null);
    }
  }

  async function toggleFavorite(context: WebContextView): Promise<void> {
    if (!context.recordingId) {
      return;
    }
    setBusyContextId(context.id);
    setError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.setFavorite(context.recordingId, !context.favorite);
      if (!outcome.ok) {
        setError(formatErrorText(outcome.error, '收藏操作失败'));
        return;
      }
      setNotice(outcome.favorite ? '已收藏关联网页对应的曲目。' : '已取消收藏（曲库条目保留）。');
      await loadContexts();
    } catch (err) {
      setError(`收藏操作异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusyContextId(null);
    }
  }

  async function unlink(context: WebContextView): Promise<void> {
    setBusyContextId(context.id);
    setError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.unlinkWebContext(context.id);
      if (!outcome.ok) {
        setError(formatErrorText(outcome.error, '解除关联失败'));
        return;
      }
      setNotice('已解除网页上下文与曲目的关联，上下文仍保留。');
      await loadContexts();
    } catch (err) {
      setError(`解除关联异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusyContextId(null);
    }
  }

  async function openContext(context: WebContextView): Promise<void> {
    setError('');
    try {
      const outcome = await window.musicbridge.openWebContext(context.id);
      if (!outcome.ok) {
        setError(outcome.error ?? '打开网页失败');
      }
    } catch (err) {
      setError(`打开网页异常：${err instanceof Error ? err.message : String(err)}`);
    }
  }

  return (
    <section>
      <h2>浏览器扩展与网页上下文</h2>
      <p className="hint">
        扩展只采集当前网页标题、URL 与可选视频播放位置，不采集音频、密码、Cookie 或表单数据。
        音频识别仍由桌面端手动触发，确认识别候选时会自动关联当前选中的网页上下文。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先登录后查看网页上下文与配对令牌。</p> : null}
      {!backendReady ? (
        <p className="failure">后端未连接（{STATE_LABEL[state]}）：网页上下文与扩展配对暂不可用。</p>
      ) : null}
      {error ? <p className="failure">{error}</p> : null}
      {notice ? <p className="notice">{notice}</p> : null}

      <h3>桌面端连接</h3>
      <p className="hint">
        在浏览器扩展中填写本机后端地址与下方配对令牌即可连接；令牌只用于本机扩展接口，重置后旧令牌立即失效。
      </p>
      {pairingError ? <p className="failure">{pairingError}</p> : null}
      {pairing ? (
        <dl className="facts">
          <div>
            <dt>后端地址</dt>
            <dd><code>{apiBaseUrl}</code></dd>
          </div>
          <div>
            <dt>绑定用户</dt>
            <dd>{pairing.boundUserId}</dd>
          </div>
          <div>
            <dt>配对令牌</dt>
            <dd>
              <code>{showToken ? pairing.token : '••••••••••••••••••••••••••••••••'}</code>
              <button type="button" className="link" onClick={() => setShowToken((prev) => !prev)}>
                {showToken ? '隐藏' : '显示'}
              </button>
              <button type="button" className="link" onClick={() => void copyToken()}>复制</button>
            </dd>
          </div>
        </dl>
      ) : ready ? (
        <p className="skipped">正在读取配对令牌…</p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          disabled={!ready || pairingBusy}
          onClick={() => void regeneratePairing()}
        >
          {pairingBusy ? '重置中…' : '重置配对令牌'}
        </button>
        <button type="button" disabled={!ready || loading} onClick={() => void loadContexts()}>
          {loading ? '刷新中…' : '刷新网页上下文'}
        </button>
      </div>

      <h3>最近的网页上下文</h3>
      {page ? (
        <p className="hint">
          共 {page.totalElements} 条 · 第 {page.page + 1} / {Math.max(page.totalPages, 1)} 页
        </p>
      ) : null}
      {page && page.items.length === 0 ? (
        <p className="skipped">暂无网页上下文：请在浏览器扩展中主动点击“获取当前网页信息”并发送。</p>
      ) : null}
      {page && page.items.length > 0 ? (
        <div className="library">
          {page.items.map((context) => (
            <article
              className={`library-item ${selectedContextId === context.id ? 'web-context-selected' : ''}`}
              key={context.id}
            >
              <header className="library-head">
                <span className="library-title">{context.pageTitle}</span>
                {selectedContextId === context.id ? <span className="tag">当前识别上下文</span> : null}
                <span className="tag">{context.pageOrigin}</span>
              </header>
              <p className="hint local-path">网页：{context.pageUrl}</p>
              <p className="library-artists">
                视频标题：{context.videoTitle ?? '不可用（页面未提供可读视频信息）'}
              </p>
              <p className="hint">
                视频位置：{context.playbackPositionMs !== null
                  ? `${Math.floor(context.playbackPositionMs / 1000)} 秒（${formatDurationMs(context.playbackPositionMs)}）`
                  : '不可用'} · 采集时间：{context.capturedAt ? formatTime(context.capturedAt) : '—'}
              </p>
              {context.recordingId ? (
                <p className="library-album">
                  已关联曲目：<strong>{context.recordingTitle ?? context.recordingId}</strong>
                  {context.favorite ? <span className="tag">收藏</span> : null}
                </p>
              ) : (
                <p className="hint">尚未关联 MusicBridge 曲目（确认识别候选时会关联当前选中的网页上下文）。</p>
              )}
              <div className="actions">
                <button
                  type="button"
                  disabled={!ready || busyContextId === context.id}
                  onClick={() => void useContext(context.id)}
                >
                  {busyContextId === context.id ? '处理中…' : '用作本次识别上下文并开始采集'}
                </button>
                <button type="button" onClick={() => void openContext(context)}>打开网页</button>
                {context.recordingId ? (
                  <>
                    <button
                      type="button"
                      disabled={busyContextId === context.id}
                      onClick={() => void toggleFavorite(context)}
                    >
                      {context.favorite ? '取消收藏' : '快捷收藏'}
                    </button>
                    <button
                      type="button"
                      disabled={busyContextId === context.id}
                      onClick={() => void unlink(context)}
                    >
                      解除关联
                    </button>
                  </>
                ) : null}
              </div>
            </article>
          ))}
        </div>
      ) : null}
    </section>
  );
}
