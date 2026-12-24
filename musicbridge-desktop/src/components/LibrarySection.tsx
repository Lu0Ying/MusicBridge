import type { LibraryItem, LibraryPage, RuntimeStatus, WebContextView } from '../types';
import { formatAlbum, formatDurationMs, formatExternalIds, formatTime, STATE_LABEL } from '../lib/format';
import { canRefreshLibrary, shouldShowStaleLibrary } from '../../electron/recognition-policy';
import { SongAcquisitionPanel } from './SongAcquisitionPanel';

export interface LibrarySectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  page: LibraryPage | null;
  error: string;
  loading: boolean;
  detailId: string | null;
  detail: LibraryItem | null;
  detailLoading: boolean;
  detailError: string;
  favoriteOnly: boolean;
  recordingContexts?: WebContextView[];
  onOpenWebContext?: (contextId: string) => void;
  onToggleFavorite: (recordingId: string, favorite: boolean) => void;
  onOpenLyrics: (recordingId: string, title: string, durationMs: number | null) => void;
  onModeChange: (favoriteOnly: boolean) => void;
  onLoadPage: (page: number) => void;
  onOpenDetail: (recordingId: string) => void;
  onCloseDetail: () => void;
}

/** 个人曲库：列表、收藏筛选、收藏开关、分页与曲目详情弹层 */
export function LibrarySection(props: LibrarySectionProps): JSX.Element {
  const {
    authenticated,
    backendReady,
    state,
    page,
    error,
    loading,
    detailId,
    detail,
    detailLoading,
    detailError,
    favoriteOnly,
    recordingContexts,
    onOpenWebContext,
    onToggleFavorite,
    onOpenLyrics,
    onModeChange,
    onLoadPage,
    onOpenDetail,
    onCloseDetail
  } = props;

  return (
    <>
      <section>
        <h2>个人曲库</h2>
        <p className="hint">
          数据来自后端曲库接口（按加入时间倒序分页）。四层实体中 Recording / Work 必有，
          ReleaseTrack / Release 允许为空；前端不构造任何演示数据。收藏仅更新已有曲库条目的收藏标记。
        </p>
        {!backendReady ? (
          <p className="failure">
            后端未连接（{STATE_LABEL[state]}）：曲库加载已停用；如仍有内容，均为断开前的旧结果。
          </p>
        ) : null}
        {!authenticated ? (
          <p className="skipped">未登录：请先登录。</p>
        ) : (
          <>
            <div className="actions">
              <button
                type="button"
                onClick={() => onLoadPage(page?.page ?? 0)}
                disabled={!canRefreshLibrary({ backendReady, authenticated }, loading)}
              >
                {loading ? '加载中…' : '刷新曲库'}
              </button>
              <button
                type="button"
                onClick={() => onModeChange(false)}
                disabled={!canRefreshLibrary({ backendReady, authenticated }, loading) || !favoriteOnly}
              >
                全部曲库
              </button>
              <button
                type="button"
                onClick={() => onModeChange(true)}
                disabled={!canRefreshLibrary({ backendReady, authenticated }, loading) || favoriteOnly}
              >
                只看收藏
              </button>
            </div>
            <p className="hint">当前视图：{favoriteOnly ? '收藏列表（GET /api/v1/library/favorites）' : '全部曲库'}</p>

            {error ? <p className="failure">{error}</p> : null}

            {page ? (
              <>
                {shouldShowStaleLibrary(backendReady, page !== null) ? (
                  <p className="failure">后端未连接：以下是断开前加载的旧数据，不代表当前曲库状态。</p>
                ) : null}
                <p className="hint">
                  共 {page.totalElements} 条 · 第 {page.page + 1} / {Math.max(page.totalPages, 1)} 页 · 每页{' '}
                  {page.size}
                </p>
                {page.items.length === 0 ? (
                  <p className="skipped">曲库为空：后端返回空列表（未在前端构造演示数据）。</p>
                ) : (
                  <div className="library">
                    {page.items.map((item) => (
                      <article
                        className="library-item library-card"
                        key={item.recording.recordingId}
                        role="button"
                        tabIndex={0}
                        aria-label={`查看 ${item.recording.title} 详情`}
                        onClick={() => onOpenDetail(item.recording.recordingId)}
                        onKeyDown={(event) => {
                          if (event.key === 'Enter' || event.key === ' ') {
                            event.preventDefault();
                            onOpenDetail(item.recording.recordingId);
                          }
                        }}
                      >
                        <header className="library-head">
                          <span className="library-title">{item.recording.title}</span>
                          {item.favorite ? <span className="tag">收藏</span> : null}
                          <span className="tag">{item.source ?? '来源未知'}</span>
                          <button
                            type="button"
                            className="link"
                            onClick={(event) => {
                              event.stopPropagation();
                              onToggleFavorite(item.recording.recordingId, !item.favorite);
                            }}
                          >
                            {item.favorite ? '取消收藏' : '收藏'}
                          </button>
                          <button
                            type="button"
                            className="link"
                            onClick={(event) => {
                              event.stopPropagation();
                              onOpenLyrics(item.recording.recordingId, item.recording.title,
                                item.recording.durationMs);
                            }}
                          >
                            歌词
                          </button>
                        </header>
                        <p className="library-artists">
                          艺人：
                          {item.recording.artists.length > 0 ? item.recording.artists.join(' / ') : '未知艺人'}
                        </p>
                        <p className="library-album">
                          专辑：{formatAlbum(item.release)}
                          {item.release?.isLocalPlaceholder ? <span className="local-badge">本地占位</span> : null}
                        </p>
                        <p className="hint">
                          加入时间：{item.addedAt ? formatTime(item.addedAt) : '—'} · 查看详情 ›
                        </p>
                      </article>
                    ))}
                  </div>
                )}
                <div className="actions">
                  <button
                    type="button"
                    onClick={() => onLoadPage(page.page - 1)}
                    disabled={!canRefreshLibrary({ backendReady, authenticated }, loading) || page.page <= 0}
                  >
                    上一页
                  </button>
                  <button
                    type="button"
                    onClick={() => onLoadPage(page.page + 1)}
                    disabled={
                      !canRefreshLibrary({ backendReady, authenticated }, loading) ||
                      page.page + 1 >= page.totalPages
                    }
                  >
                    下一页
                  </button>
                </div>
              </>
            ) : !loading && !error ? (
              <p className="skipped">尚未加载曲库。</p>
            ) : null}
          </>
        )}
      </section>

      {detailId ? (
        <div className="detail-overlay" role="presentation" onClick={onCloseDetail}>
          <div
            className="detail-panel"
            role="dialog"
            aria-modal="true"
            aria-label="曲目详情"
            onClick={(event) => event.stopPropagation()}
          >
            <header className="detail-head">
              <h3>曲目详情</h3>
              <button type="button" className="detail-close" onClick={onCloseDetail}>
                关闭
              </button>
            </header>
            {!backendReady && detail ? (
              <p className="failure">后端未连接：以下为断开前读取的详情，可能已过期。</p>
            ) : null}
            {detailLoading ? <p className="skipped">详情加载中…</p> : null}
            {detailError ? <p className="failure">{detailError}</p> : null}
            {detail ? (
              <>
                <div className="actions">
                  <button
                    type="button"
                    onClick={() => onToggleFavorite(detail.recording.recordingId, !detail.favorite)}
                  >
                    {detail.favorite ? '取消收藏' : '收藏'}
                  </button>
                  <button
                    type="button"
                    onClick={() => onOpenLyrics(detail.recording.recordingId, detail.recording.title,
                      detail.recording.durationMs)}
                  >
                    查看歌词
                  </button>
                  <span className="hint">{detail.favorite ? '已收藏（点击可取消，不会删除曲库条目）' : '未收藏'}</span>
                </div>
                <p className="detail-album-line">
                  专辑：<strong>{formatAlbum(detail.release)}</strong>
                  {detail.release?.isLocalPlaceholder ? <span className="local-badge">本地占位</span> : null}
                </p>
                {detail.release?.isLocalPlaceholder ? (
                  <p className="hint">该专辑为本地占位发行，仅由识别候选推导，未经外部权威核实。</p>
                ) : null}
                <dl className="facts detail-facts">
                  <div>
                    <dt>Recording</dt>
                    <dd>{detail.recording.title}</dd>
                  </div>
                  <div>
                    <dt>Recording ID</dt>
                    <dd>{detail.recording.recordingId}</dd>
                  </div>
                  <div>
                    <dt>艺人</dt>
                    <dd>
                      {detail.recording.artists.length > 0 ? detail.recording.artists.join(' / ') : '未知艺人'}
                    </dd>
                  </div>
                  <div>
                    <dt>时长</dt>
                    <dd>{formatDurationMs(detail.recording.durationMs)}</dd>
                  </div>
                  <div>
                    <dt>版本类型</dt>
                    <dd>{detail.recording.versionType || '—'}</dd>
                  </div>
                  <div>
                    <dt>外部标识</dt>
                    <dd>{formatExternalIds(detail.recording.externalIds)}</dd>
                  </div>
                  <div>
                    <dt>Work</dt>
                    <dd>
                      {detail.work.title} · {detail.work.language ?? '语言未知'}
                      {detail.work.localPlaceholder ? ' · 本地占位' : ''}
                    </dd>
                  </div>
                  <div>
                    <dt>Work ID</dt>
                    <dd>{detail.work.workId}</dd>
                  </div>
                  <div>
                    <dt>ReleaseTrack</dt>
                    <dd>
                      {detail.releaseTrack
                        ? `Disc ${detail.releaseTrack.discNumber} · Track ${detail.releaseTrack.trackNumber} · 位置 ${detail.releaseTrack.position} · ${formatDurationMs(
                            detail.releaseTrack.durationMs
                          )}`
                        : '无关联发行曲目（null）'}
                    </dd>
                  </div>
                  <div>
                    <dt>Release</dt>
                    <dd>
                      {detail.release
                        ? `${detail.release.title} · 发行日期 ${detail.release.releaseDate ?? '—'} · 地区 ${
                            detail.release.country ?? '—'
                          } · 状态 ${detail.release.status ?? '—'} · 介质 ${
                            detail.release.mediumFormat ?? '—'
                          }${detail.release.isLocalPlaceholder ? ' · 本地占位发行' : ''}`
                        : '无关联发行（null）'}
                    </dd>
                  </div>
                  <div>
                    <dt>加入时间</dt>
                    <dd>{detail.addedAt ? formatTime(detail.addedAt) : '—'}</dd>
                  </div>
                  <div>
                    <dt>来源 / 收藏</dt>
                    <dd>
                      {detail.source ?? '来源未知'} · {detail.favorite ? '已收藏' : '未收藏'}
                    </dd>
                  </div>
                </dl>
                <div className="detail-web-contexts">
                  <h4>关联的网页上下文</h4>
                  {(recordingContexts ?? []).length === 0 ? (
                    <p className="hint">该曲目尚未关联浏览器网页上下文。</p>
                  ) : (
                    <ul className="candidates">
                      {(recordingContexts ?? []).map((context) => (
                        <li key={context.id}>
                          <strong>{context.pageTitle}</strong> · {context.pageOrigin}
                          {context.videoTitle ? ` · 视频：${context.videoTitle}` : ''}
                          {context.playbackPositionMs !== null
                            ? ` · 位置 ${Math.floor(context.playbackPositionMs / 1000)} 秒`
                            : ''}
                          {context.capturedAt ? ` · 采集于 ${formatTime(context.capturedAt)}` : ''}
                          <br />
                          <span className="local-path">{context.pageUrl}</span>
                          {onOpenWebContext ? (
                            <button
                              type="button"
                              className="link"
                              onClick={() => onOpenWebContext(context.id)}
                            >
                              打开网页
                            </button>
                          ) : null}
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
                <SongAcquisitionPanel
                  recordingId={detail.recording.recordingId}
                  title={detail.recording.title}
                  artists={detail.recording.artists}
                  authenticated={authenticated}
                  backendReady={backendReady}
                />
              </>
            ) : null}
          </div>
        </div>
      ) : null}
    </>
  );
}
