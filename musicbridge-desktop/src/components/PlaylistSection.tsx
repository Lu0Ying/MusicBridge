import { useCallback, useEffect, useState } from 'react';
import type { LibraryItem, PlaylistItemsPage, PlaylistSummary, RuntimeStatus } from '../types';
import { formatAlbum, formatTime, STATE_LABEL } from '../lib/format';

export interface PlaylistSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
}

/** 简单歌单：创建、重命名、删除、添加/移除曲库歌曲、查看歌单歌曲 */
export function PlaylistSection(props: PlaylistSectionProps): JSX.Element {
  const { authenticated, backendReady, state } = props;
  const [playlists, setPlaylists] = useState<PlaylistSummary[]>([]);
  const [libraryItems, setLibraryItems] = useState<LibraryItem[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedPage, setSelectedPage] = useState<PlaylistItemsPage | null>(null);
  const [newTitle, setNewTitle] = useState('');
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editTitle, setEditTitle] = useState('');
  const [recordingToAdd, setRecordingToAdd] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const ready = authenticated && backendReady;

  const loadPlaylists = useCallback(async (): Promise<void> => {
    if (!ready) {
      return;
    }
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.listPlaylists();
      if (!outcome.ok || !outcome.items) {
        setError(`歌单加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
        return;
      }
      setPlaylists(outcome.items);
      if (selectedId && !outcome.items.some((item) => item.playlistId === selectedId)) {
        setSelectedId(null);
        setSelectedPage(null);
      }
    } catch (err) {
      setError(`歌单加载异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, [ready, selectedId]);

  const loadLibraryOptions = useCallback(async (): Promise<void> => {
    if (!ready) {
      return;
    }
    try {
      const outcome = await window.musicbridge.listLibrary(0, 100);
      if (outcome.ok && outcome.page) {
        setLibraryItems(outcome.page.items);
      }
    } catch {
      // 曲库下拉加载失败不阻断歌单列表
    }
  }, [ready]);

  const loadItems = useCallback(async (playlistId: string): Promise<void> => {
    if (!ready) {
      return;
    }
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.listPlaylistItems(playlistId, 0, 100);
      if (!outcome.ok || !outcome.page) {
        setError(`歌单歌曲加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
        return;
      }
      setSelectedPage(outcome.page);
    } catch (err) {
      setError(`歌单歌曲加载异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, [ready]);

  useEffect(() => {
    if (ready) {
      void loadPlaylists();
      void loadLibraryOptions();
    }
  }, [ready, loadPlaylists, loadLibraryOptions]);

  async function createPlaylist(): Promise<void> {
    setError('');
    setNotice('');
    const outcome = await window.musicbridge.createPlaylist(newTitle.trim());
    if (!outcome.ok || !outcome.playlist) {
      setError(`创建歌单失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
      return;
    }
    setNewTitle('');
    setNotice(`已创建歌单「${outcome.playlist.title}」`);
    await loadPlaylists();
  }

  async function renamePlaylist(playlistId: string): Promise<void> {
    setError('');
    setNotice('');
    const outcome = await window.musicbridge.renamePlaylist(playlistId, editTitle.trim());
    if (!outcome.ok || !outcome.playlist) {
      setError(`重命名失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
      return;
    }
    setEditingId(null);
    setEditTitle('');
    setNotice(`已重命名为「${outcome.playlist.title}」`);
    await loadPlaylists();
    if (selectedId) {
      await loadItems(selectedId);
    }
  }

  async function deletePlaylist(playlist: PlaylistSummary): Promise<void> {
    if (!window.confirm(`确定删除歌单「${playlist.title}」？只删除歌单，不会删除曲库中的歌曲。`)) {
      return;
    }
    setError('');
    setNotice('');
    const outcome = await window.musicbridge.deletePlaylist(playlist.playlistId);
    if (!outcome.ok) {
      setError(`删除歌单失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
      return;
    }
    setNotice(`已删除歌单「${playlist.title}」（歌曲仍保留在曲库）`);
    if (selectedId === playlist.playlistId) {
      setSelectedId(null);
      setSelectedPage(null);
    }
    await loadPlaylists();
  }

  async function addSong(playlistId: string): Promise<void> {
    if (!recordingToAdd) {
      setError('请先从曲库选择一首歌曲');
      return;
    }
    setError('');
    setNotice('');
    const outcome = await window.musicbridge.addPlaylistItem(playlistId, recordingToAdd);
    if (!outcome.ok) {
      setError(`添加歌曲失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
      return;
    }
    setNotice(outcome.added ? '已添加到歌单' : '该歌曲已在歌单中（未重复添加）');
    await loadPlaylists();
    await loadItems(playlistId);
  }

  async function removeSong(playlistId: string, recordingId: string): Promise<void> {
    setError('');
    setNotice('');
    const outcome = await window.musicbridge.removePlaylistItem(playlistId, recordingId);
    if (!outcome.ok) {
      setError(`移除歌曲失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
      return;
    }
    setNotice('已从歌单移除（曲库与收藏状态不受影响）');
    await loadPlaylists();
    await loadItems(playlistId);
  }

  return (
    <section>
      <h2>我的歌单</h2>
      <p className="hint">
        简单歌单：创建、重命名、删除歌单，添加/移除曲库歌曲。删除歌单只删除关联，不会删除歌曲或收藏。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先登录。</p> : null}
      {!backendReady ? <p className="failure">后端未连接（{STATE_LABEL[state]}）：歌单操作已停用。</p> : null}
      {error ? <p className="failure">{error}</p> : null}
      {notice ? <p className="notice">{notice}</p> : null}

      <div className="actions">
        <input
          value={newTitle}
          maxLength={255}
          placeholder="新歌单名称"
          disabled={!ready || loading}
          onChange={(event) => setNewTitle(event.target.value)}
        />
        <button type="button" disabled={!ready || loading || !newTitle.trim()} onClick={() => void createPlaylist()}>
          创建歌单
        </button>
        <button type="button" disabled={!ready || loading} onClick={() => void loadPlaylists()}>
          {loading ? '加载中…' : '刷新歌单'}
        </button>
      </div>

      {playlists.length === 0 ? (
        <p className="skipped">{ready ? '还没有歌单，先创建一个。' : '等待登录与后端就绪。'}</p>
      ) : (
        <div className="library">
          {playlists.map((playlist) => (
            <article
              key={playlist.playlistId}
              className={`library-item playlist-card${selectedId === playlist.playlistId ? ' playlist-selected' : ''}`}
            >
              <header className="library-head">
                {editingId === playlist.playlistId ? (
                  <input
                    value={editTitle}
                    maxLength={255}
                    onChange={(event) => setEditTitle(event.target.value)}
                  />
                ) : (
                  <span className="library-title">{playlist.title}</span>
                )}
                <span className="tag">{playlist.itemCount} 首</span>
              </header>
              <p className="hint">
                创建：{formatTime(playlist.createdAt)} · 更新：{formatTime(playlist.updatedAt)}
              </p>
              <div className="actions">
                <button
                  type="button"
                  disabled={!ready || loading}
                  onClick={() => {
                    setSelectedId(playlist.playlistId);
                    void loadItems(playlist.playlistId);
                  }}
                >
                  {selectedId === playlist.playlistId ? '刷新歌曲' : '查看歌曲'}
                </button>
                {editingId === playlist.playlistId ? (
                  <>
                    <button
                      type="button"
                      disabled={!ready || loading || !editTitle.trim()}
                      onClick={() => void renamePlaylist(playlist.playlistId)}
                    >
                      保存名称
                    </button>
                    <button type="button" onClick={() => setEditingId(null)}>
                      取消
                    </button>
                  </>
                ) : (
                  <button
                    type="button"
                    disabled={!ready || loading}
                    onClick={() => {
                      setEditingId(playlist.playlistId);
                      setEditTitle(playlist.title);
                    }}
                  >
                    重命名
                  </button>
                )}
                <button
                  type="button"
                  disabled={!ready || loading}
                  onClick={() => void deletePlaylist(playlist)}
                >
                  删除歌单
                </button>
              </div>
            </article>
          ))}
        </div>
      )}

      {selectedId ? (
        <div className="probe">
          <h3>歌单歌曲</h3>
          <div className="actions">
            <select
              value={recordingToAdd}
              disabled={!ready || loading}
              onChange={(event) => setRecordingToAdd(event.target.value)}
            >
              <option value="">从曲库选择歌曲…</option>
              {libraryItems.map((item) => (
                <option key={item.recording.recordingId} value={item.recording.recordingId}>
                  {item.recording.title} · {item.recording.artists.join(' / ') || '未知艺人'}
                </option>
              ))}
            </select>
            <button
              type="button"
              disabled={!ready || loading || !recordingToAdd}
              onClick={() => void addSong(selectedId)}
            >
              添加到歌单
            </button>
          </div>
          {selectedPage ? (
            <>
              <p className="hint">
                歌单「{selectedPage.title}」共 {selectedPage.totalElements} 首
              </p>
              {selectedPage.items.length === 0 ? (
                <p className="skipped">歌单内还没有歌曲。</p>
              ) : (
                <div className="library">
                  {selectedPage.items.map((item) => (
                    <article className="library-item" key={item.playlistItemId}>
                      <header className="library-head">
                        <span className="library-title">{item.recording.title}</span>
                        {item.favorite ? <span className="tag">收藏</span> : null}
                        <button
                          type="button"
                          className="link"
                          disabled={!ready || loading}
                          onClick={() => void removeSong(selectedId, item.recording.recordingId)}
                        >
                          从歌单移除
                        </button>
                      </header>
                      <p className="library-artists">
                        艺人：{item.recording.artists.join(' / ') || '未知艺人'} · 专辑：{formatAlbum(item.release)}
                      </p>
                      <p className="hint">加入歌单时间：{formatTime(item.addedAt)}</p>
                    </article>
                  ))}
                </div>
              )}
            </>
          ) : (
            <p className="skipped">歌曲列表未加载。</p>
          )}
        </div>
      ) : null}
    </section>
  );
}
