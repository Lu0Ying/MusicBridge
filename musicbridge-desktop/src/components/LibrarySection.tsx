import type { LibraryPage, RuntimeStatus } from '../types';
import type { PlayerStatus } from './PlayerBar';
import { formatAlbum, formatTime, STATE_LABEL } from '../lib/format';
import { canRefreshLibrary, shouldShowStaleLibrary } from '../../electron/recognition-policy';

export interface LibrarySectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  page: LibraryPage | null;
  error: string;
  loading: boolean;
  favoriteOnly: boolean;
  /** 本地音乐导入进行中：禁用来避免重复打开文件选择框 */
  importing: boolean;
  onImportLocal: () => void;
  /** 在主界面播放器中播放/暂停该歌曲（不打开悬浮监听面板） */
  onPlayTrack: (track: { recordingId: string; title: string; artists: string[] }) => void;
  playingRecordingId: string | null;
  playerStatus: PlayerStatus;
  /** 收藏列表加载时使用（与全部曲库不同接口） */
  onToggleFavorite: (recordingId: string, favorite: boolean) => void;
  /** 删除/移出曲库进行中的 recordingId：禁用该行删除按钮避免重复请求 */
  removingRecordingId: string | null;
  onRemoveFromLibrary: (recordingId: string, title: string) => void;
  onOpenLyrics: (recordingId: string, title: string, durationMs: number | null) => void;
  onModeChange: (favoriteOnly: boolean) => void;
  onLoadPage: (page: number) => void;
  onOpenDetail: (recordingId: string) => void;
}

/** 曲库列表：全部歌曲 / 收藏筛选、收藏开关、分页与歌曲详情入口 */
export function LibrarySection(props: LibrarySectionProps): JSX.Element {
  const {
    authenticated,
    backendReady,
    state,
    page,
    error,
    loading,
    favoriteOnly,
    importing,
    onImportLocal,
    onPlayTrack,
    playingRecordingId,
    playerStatus,
    onToggleFavorite,
    removingRecordingId,
    onRemoveFromLibrary,
    onOpenLyrics,
    onModeChange,
    onLoadPage,
    onOpenDetail
  } = props;

  const canRefresh = canRefreshLibrary({ backendReady, authenticated }, loading);
  const canImport = canRefresh && !importing;
  const items = page?.items ?? [];

  return (
    <div className="library-view">
      {!backendReady ? (
        <p className="failure">
          后端未连接（{STATE_LABEL[state]}）：曲库加载已停用；如仍有内容，均为断开前的旧结果。
        </p>
      ) : null}
      {!authenticated ? (
        <p className="skipped">未登录：请先登录。</p>
      ) : (
        <>
          <div className="library-toolbar">
            <div className="segmented">
              <button
                type="button"
                className={favoriteOnly ? '' : 'active'}
                onClick={() => onModeChange(false)}
                disabled={!canRefresh}
              >
                全部歌曲
              </button>
              <button
                type="button"
                className={favoriteOnly ? 'active' : ''}
                onClick={() => onModeChange(true)}
                disabled={!canRefresh}
              >
                只看收藏
              </button>
            </div>
            <div className="toolbar-meta">
              {page ? <span className="muted-text">共 {page.totalElements} 首</span> : null}
              <button
                type="button"
                className="ghost-button"
                onClick={() => onLoadPage(page?.page ?? 0)}
                disabled={!canRefresh}
              >
                {loading ? '刷新中…' : '刷新'}
              </button>
              <button
                type="button"
                className="primary-pill"
                onClick={onImportLocal}
                disabled={!canImport}
              >
                {importing ? '导入中…' : '导入本地音乐'}
              </button>
            </div>
          </div>

          {error ? <p className="failure">{error}</p> : null}
          {shouldShowStaleLibrary(backendReady, page !== null) ? (
            <p className="failure">后端未连接：以下是断开前加载的旧数据，不代表当前曲库状态。</p>
          ) : null}

          {page ? (
            <>
              {items.length === 0 ? (
                <div className="empty-state">
                  <div className="empty-icon" aria-hidden="true">♪</div>
                  <strong>{favoriteOnly ? '还没有收藏歌曲' : '曲库还没有歌曲'}</strong>
                  <p>
                    {favoriteOnly
                      ? '在歌曲列表里点击星标收藏，歌曲会出现在这里。'
                      : '完成一次识别并确认候选，或导入本机已有音频文件，歌曲就会加入曲库。'}
                  </p>
                  {!favoriteOnly ? (
                    <button
                      type="button"
                      className="primary-pill"
                      onClick={onImportLocal}
                      disabled={!canImport}
                    >
                      {importing ? '导入中…' : '导入本地音乐'}
                    </button>
                  ) : null}
                </div>
              ) : (
                <div className="track-list" role="list">
                  {items.map((item, index) => (
                    <article
                      className="track-row"
                      key={item.recording.recordingId}
                      role="listitem"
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
                      <div className={`track-cover cover-tone-${index % 4}`} aria-hidden="true">
                        {item.recording.title.slice(0, 1) || '♪'}
                      </div>
                      <div className="track-main">
                        <span className="track-title">{item.recording.title}</span>
                        <span className="track-artists">
                          {item.recording.artists.length > 0 ? item.recording.artists.join(' / ') : '未知艺人'}
                        </span>
                      </div>
                      <div className="track-album">
                        <span>{formatAlbum(item.release)}</span>
                        {item.release?.isLocalPlaceholder ? <span className="local-badge">本地占位</span> : null}
                      </div>
                      <div className="track-extra">
                        {item.addedAt ? formatTime(item.addedAt) : '—'}
                      </div>
                      <div className="track-actions">
                        <button
                          type="button"
                          className={`icon-button track-play${playingRecordingId === item.recording.recordingId ? ' is-active' : ''}`}
                          title={
                            playingRecordingId === item.recording.recordingId && playerStatus === 'PLAYING'
                              ? '暂停'
                              : playingRecordingId === item.recording.recordingId && playerStatus === 'LOADING'
                                ? '加载中…'
                                : '播放'
                          }
                          aria-label={`播放 ${item.recording.title}`}
                          onClick={(event) => {
                            event.stopPropagation();
                            onPlayTrack({
                              recordingId: item.recording.recordingId,
                              title: item.recording.title,
                              artists: item.recording.artists
                            });
                          }}
                        >
                          {playingRecordingId === item.recording.recordingId && playerStatus === 'PLAYING'
                            ? '❚❚'
                            : '▶'}
                        </button>
                        <button
                          type="button"
                          className={`icon-button${item.favorite ? ' is-active' : ''}`}
                          title={item.favorite ? '取消收藏' : '收藏'}
                          aria-label={item.favorite ? '取消收藏' : '收藏'}
                          onClick={(event) => {
                            event.stopPropagation();
                            onToggleFavorite(item.recording.recordingId, !item.favorite);
                          }}
                        >
                          {item.favorite ? '★' : '☆'}
                        </button>
                        <button
                          type="button"
                          className="ghost-button small"
                          onClick={(event) => {
                            event.stopPropagation();
                            onOpenLyrics(
                              item.recording.recordingId,
                              item.recording.title,
                              item.recording.durationMs
                            );
                          }}
                        >
                          歌词
                        </button>
                        <button
                          type="button"
                          className="ghost-button small danger track-remove"
                          title="从曲库删除（不会删除本机音频文件）"
                          aria-label={`从曲库删除 ${item.recording.title}`}
                          disabled={removingRecordingId === item.recording.recordingId}
                          onClick={(event) => {
                            event.stopPropagation();
                            onRemoveFromLibrary(
                              item.recording.recordingId,
                              item.recording.title
                            );
                          }}
                        >
                          {removingRecordingId === item.recording.recordingId ? '删除中…' : '删除'}
                        </button>
                      </div>
                    </article>
                  ))}
                </div>
              )}
              {page.totalPages > 1 ? (
                <div className="pagination">
                  <button
                    type="button"
                    className="ghost-button"
                    onClick={() => onLoadPage(page.page - 1)}
                    disabled={!canRefresh || page.page <= 0}
                  >
                    上一页
                  </button>
                  <span className="muted-text">
                    第 {page.page + 1} / {page.totalPages} 页
                  </span>
                  <button
                    type="button"
                    className="ghost-button"
                    onClick={() => onLoadPage(page.page + 1)}
                    disabled={!canRefresh || page.page + 1 >= page.totalPages}
                  >
                    下一页
                  </button>
                </div>
              ) : null}
            </>
          ) : !loading && !error ? (
            <p className="skipped">尚未加载曲库。</p>
          ) : null}
          {loading && !page ? <p className="skipped">曲库加载中…</p> : null}
        </>
      )}
    </div>
  );
}
