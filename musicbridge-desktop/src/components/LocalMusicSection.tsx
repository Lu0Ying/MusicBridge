import { useCallback, useEffect, useState } from 'react';
import type { DownloadUpdateEvent, LocalFileView, LocalMusicSettings } from '../types';
import { formatBytes } from './SongAcquisitionPanel';
import { ErrorNotice } from './ErrorNotice';
import { formatErrorText } from '../lib/errors';

export interface LocalMusicSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  /** 嵌入设置页时只显示已保存文件列表，目录选择由设置页统一提供 */
  embedded?: boolean;
}

/** 本地音乐管理：展示保存目录与全部已关联文件，支持检查、打开目录、区分移除关联与删除文件 */
export function LocalMusicSection(props: LocalMusicSectionProps): JSX.Element {
  const { embedded = false } = props;
  const [settings, setSettings] = useState<LocalMusicSettings | null>(null);
  const [files, setFiles] = useState<LocalFileView[]>([]);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [loading, setLoading] = useState(false);
  const [busyFileId, setBusyFileId] = useState<string | null>(null);

  const loadFiles = useCallback(async (): Promise<void> => {
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.listLocalFiles(null);
      if (!outcome.ok) {
        setError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_SAVE_FAILED', message: outcome.error, retryable: outcome.retryable }, '读取本地文件失败') : '读取本地文件失败');
        return;
      }
      setFiles(outcome.files);
    } catch (err) {
      setError(`读取本地文件异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    window.musicbridge.getLocalMusicSettings()
      .then((value) => setSettings(value))
      .catch((err: unknown) =>
        setError(`读取保存目录失败：${err instanceof Error ? err.message : String(err)}`));
    void loadFiles();
    const unsubscribe = window.musicbridge.onDownloadUpdate((event: DownloadUpdateEvent) => {
      if (event.phase === 'SAVED') {
        void loadFiles();
      }
    });
    return unsubscribe;
  }, [loadFiles]);

  async function chooseDirectory(): Promise<void> {
    setError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.chooseLocalMusicDirectory();
      if (outcome.settings) {
        setSettings(outcome.settings);
      }
      if (outcome.canceled) {
        return;
      }
      if (!outcome.ok) {
        setError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_MUSIC_DIRECTORY_INVALID', message: outcome.error, retryable: outcome.retryable }, '设置保存目录失败') : '设置保存目录失败');
        return;
      }
      setNotice('本地音乐保存目录已更新并持久化。');
    } catch (err) {
      setError(`选择目录异常：${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function openFolder(fileId: string): Promise<void> {
    setError('');
    try {
      const outcome = await window.musicbridge.openLocalFileFolder(fileId);
      if (!outcome.ok) {
        setError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_FILE_NOT_FOUND', message: outcome.error, retryable: outcome.retryable }, '打开目录失败') : '打开目录失败');
      }
    } catch (err) {
      setError(`打开目录异常：${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function removeFile(file: LocalFileView, deletePhysical: boolean): Promise<void> {
    const confirmed = window.confirm(
      deletePhysical
        ? `确认删除实际文件？\n${file.filePath}\n\n只删除本机文件与关联，不会删除曲库歌曲、收藏或歌单。`
        : `确认仅移除本地文件关联？\n${file.filePath}\n\n文件本身会保留，曲库歌曲、收藏或歌单不受影响。`
    );
    if (!confirmed) {
      return;
    }
    setBusyFileId(file.id);
    setError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.removeLocalFile(file.id, deletePhysical);
      if (!outcome.ok) {
        setError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_SAVE_FAILED', message: outcome.error, retryable: outcome.retryable }, '操作失败') : '操作失败');
        return;
      }
      setFiles((prev) => prev.filter((item) => item.id !== file.id));
      setNotice(deletePhysical ? '已删除实际文件并移除关联。' : '已移除关联，文件仍保留。');
    } catch (err) {
      setError(`本地文件操作异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusyFileId(null);
    }
  }

  return (
    <section className={embedded ? 'local-music-embedded' : undefined}>
      {!embedded ? (
        <>
          <h2>本地音乐文件</h2>
          <p className="hint">
            本地文件路径只保存在本机配置中，不上传后端数据库；删除本地文件不会删除曲库歌曲、收藏或歌单。
          </p>
        </>
      ) : null}
      {error ? <p className="failure">{error}</p> : null}
      {notice ? <p className="notice">{notice}</p> : null}
      {!embedded ? (
        <div className="acquisition-block">
          <div className="acquisition-head">
            <strong>本地音乐保存目录</strong>
            <button type="button" onClick={() => void chooseDirectory()}>选择目录</button>
          </div>
          <p className="hint local-path">
            {settings ? settings.downloadDirectory : '加载中…'}
            {settings && !settings.configured ? '（当前使用默认目录）' : ''}
          </p>
          <p className="hint">默认目录：{settings?.defaultDirectory ?? '—'}</p>
        </div>
      ) : null}

      <div className="acquisition-head">
        <strong>已保存的本地文件</strong>
        <button type="button" disabled={loading} onClick={() => void loadFiles()}>
          {loading ? '检查中…' : '检查文件状态'}
        </button>
      </div>
      {files.length === 0 && !loading ? (
        <p className="skipped">尚未保存或导入任何本地音乐文件。可在曲库歌曲详情中获取或导入。</p>
      ) : (
        <div className="library">
          {files.map((file) => (
            <article className="library-item" key={file.id}>
              <header className="library-head">
                <span className="library-title">{file.fileName}</span>
                <span className="tag">{file.format}</span>
                <span className={`tag ${file.status === 'OK' ? 'status-succeeded' : 'status-failed'}`}>
                  {file.status === 'OK' ? '文件正常' : file.status === 'MISSING' ? '文件缺失' : '文件已变化'}
                </span>
                <span className="tag">{file.managed ? '应用保存' : '本地导入'}</span>
              </header>
              <p className="library-artists">
                歌曲：{file.title}
                {file.artists.length > 0 ? ` · ${file.artists.join(' / ')}` : ''}
              </p>
              <p className="hint local-path">路径：{file.filePath}</p>
              <p className="hint">
                大小：{formatBytes(file.sizeBytes)} · Recording：{file.recordingId}
                {file.license ? ` · 许可：${file.license}` : ''}
              </p>
              {file.status === 'MISSING' ? (
                <ErrorNotice error={{
                  code: 'LOCAL_FILE_NOT_FOUND',
                  message: '本地音乐文件已不存在，请重新关联文件。',
                  retryable: false
                }} />
              ) : null}
              {file.status === 'MODIFIED' ? (
                <ErrorNotice error={{
                  code: 'LOCAL_FILE_MODIFIED',
                  message: '本地音乐文件大小或内容已变化，请检查文件。',
                  retryable: false
                }} />
              ) : null}
              <div className="actions">
                <button type="button"
                  disabled={busyFileId === file.id}
                  onClick={() => void openFolder(file.id)}>
                  打开所在目录
                </button>
                <button type="button"
                  disabled={busyFileId === file.id}
                  onClick={() => void removeFile(file, false)}>
                  移除关联（保留文件）
                </button>
                <button type="button"
                  disabled={busyFileId === file.id}
                  onClick={() => void removeFile(file, true)}>
                  删除实际文件（需确认）
                </button>
              </div>
            </article>
          ))}
        </div>
      )}
    </section>
  );
}
