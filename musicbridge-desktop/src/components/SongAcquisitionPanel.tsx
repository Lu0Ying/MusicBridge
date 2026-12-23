import { useCallback, useEffect, useState } from 'react';
import { ErrorNotice } from './ErrorNotice';
import { formatErrorText } from '../lib/errors';
import type {
  DownloadTaskView,
  DownloadUpdateEvent,
  LocalFileView,
  RecordingDownloadSource,
  RecordingSourcesView,
  RecordingSourceCapability
} from '../types';

const CAPABILITY_LABEL: Record<string, string> = {
  DOWNLOAD: '完整下载',
  PREVIEW: '试听',
  STORE_PAGE: '购买 / 商店页面',
  LOCAL_FILE: '本地文件'
};

const TASK_STATUS_LABEL: Record<string, string> = {
  READY: '等待开始',
  RUNNING: '下载中',
  COMPLETED: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消'
};

const DOWNLOAD_REASON_TEXT: Record<string, string> = {
  PROVIDER_DISABLED: '没有启用且配置完整的下载来源',
  NO_DOWNLOAD_SOURCE: '当前歌曲没有可用的合法完整音乐下载来源',
  DOWNLOAD_NOT_ALLOWED: '来源许可不符合要求或未明确允许完整下载',
  LICENSE_NOT_ALLOWED: '来源缺少明确允许下载的许可信息，无法提供下载',
  SOURCE_ACCESS_RESTRICTED: '来源访问受限，无法提供完整文件下载',
  SOURCE_MISMATCH: '找到的来源与歌曲信息不匹配，未提供下载',
  UNSUPPORTED_FORMAT: '来源不支持可下载的目标音频格式',
  UPSTREAM_LIMITED: '来源限流，请稍后重试',
  PROVIDER_UNAVAILABLE: '来源暂不可用，请稍后重试'
};

export function formatBytes(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value) || value < 0) {
    return '—';
  }
  if (value < 1024) {
    return `${value} B`;
  }
  if (value < 1024 * 1024) {
    return `${(value / 1024).toFixed(1)} KB`;
  }
  if (value < 1024 * 1024 * 1024) {
    return `${(value / (1024 * 1024)).toFixed(1)} MB`;
  }
  return `${(value / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function capabilityText(capability: RecordingSourceCapability): string {
  if (capability.available) {
    return capability.detail || '可用';
  }
  switch (capability.reason) {
    case 'TERMS_UNVERIFIED':
      return '试听合规条款尚未确认，当前不提供试听（请在识别结果面板按 M2 流程使用）';
    case 'PREVIEW_ONLY_IN_RECOGNITION':
      return capability.detail || '试听仅在识别结果候选面板按 M2 流程提供';
    case 'PROVIDER_DISABLED':
      return capability.detail || '来源未启用';
    case 'NO_STORE_PAGE':
      return capability.detail || '未找到该歌曲的商店页面';
    case 'NO_DOWNLOAD_SOURCE':
      return capability.detail || DOWNLOAD_REASON_TEXT.NO_DOWNLOAD_SOURCE;
    case 'DOWNLOAD_NOT_ALLOWED':
      return capability.detail || DOWNLOAD_REASON_TEXT.DOWNLOAD_NOT_ALLOWED;
    case 'UPSTREAM_LIMITED':
      return capability.detail || DOWNLOAD_REASON_TEXT.UPSTREAM_LIMITED;
    default:
      return capability.detail || capability.reason || '不可用';
  }
}

export interface SongAcquisitionPanelProps {
  recordingId: string;
  title: string;
  artists: string[];
  authenticated: boolean;
  backendReady: boolean;
}

/**
 * 曲目详情内的 M6 获取面板：来源能力分类、确认下载、任务进度/取消、本地文件导入与管理。
 * Renderer 只调用受控 IPC；文件路径仅用于展示，所有文件系统操作在主进程执行。
 */
export function SongAcquisitionPanel(props: SongAcquisitionPanelProps): JSX.Element {
  const { recordingId, title, artists, authenticated, backendReady } = props;
  const [sources, setSources] = useState<RecordingSourcesView | null>(null);
  const [sourcesLoading, setSourcesLoading] = useState(false);
  const [sourcesError, setSourcesError] = useState('');
  const [localFiles, setLocalFiles] = useState<LocalFileView[]>([]);
  const [localError, setLocalError] = useState('');
  const [tasks, setTasks] = useState<DownloadTaskView[]>([]);
  const [tasksError, setTasksError] = useState('');
  const [confirmingSourceId, setConfirmingSourceId] = useState<string | null>(null);
  const [busySourceId, setBusySourceId] = useState<string | null>(null);
  const [busyFileId, setBusyFileId] = useState<string | null>(null);
  const [notice, setNotice] = useState('');
  const ready = authenticated && backendReady;

  const loadSources = useCallback(async (): Promise<void> => {
    if (!ready) {
      setSources(null);
      setSourcesError('未登录或后端未就绪：来源查询不可用。');
      return;
    }
    setSourcesLoading(true);
    setSourcesError('');
    try {
      const outcome = await window.musicbridge.listRecordingSources(recordingId);
      if (!outcome.ok || !outcome.sources) {
        setSources(null);
        setSourcesError(
          formatErrorText(outcome.error, '来源查询失败')
        );
        return;
      }
      setSources(outcome.sources);
    } catch (error) {
      setSourcesError(`来源查询异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setSourcesLoading(false);
    }
  }, [recordingId, ready]);

  const loadLocalFiles = useCallback(async (): Promise<void> => {
    setLocalError('');
    try {
      const outcome = await window.musicbridge.listLocalFiles(recordingId);
      if (!outcome.ok) {
        setLocalError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_SAVE_FAILED', message: outcome.error, retryable: outcome.retryable }, '读取本地文件失败') : '读取本地文件失败');
        return;
      }
      setLocalFiles(outcome.files);
    } catch (error) {
      setLocalError(`读取本地文件异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }, [recordingId]);

  const loadTasks = useCallback(async (): Promise<void> => {
    if (!ready) {
      setTasks([]);
      return;
    }
    setTasksError('');
    try {
      const outcome = await window.musicbridge.listDownloads(0, 50);
      if (!outcome.ok) {
        setTasksError(
          formatErrorText(outcome.error, '下载任务加载失败')
        );
        return;
      }
      setTasks(outcome.items.filter((task) => task.recordingId === recordingId));
    } catch (error) {
      setTasksError(`下载任务加载异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }, [ready, recordingId]);

  useEffect(() => {
    void loadSources();
    void loadLocalFiles();
    void loadTasks();
  }, [loadSources, loadLocalFiles, loadTasks]);

  useEffect(() => {
    const unsubscribe = window.musicbridge.onDownloadUpdate((event: DownloadUpdateEvent) => {
      if (event.task.recordingId !== recordingId) {
        return;
      }
      setTasks((prev) => {
        const next = prev.filter((item) => item.taskId !== event.task.taskId);
        next.unshift(event.task);
        return next.sort((left, right) =>
          (right.createdAt ?? '').localeCompare(left.createdAt ?? ''));
      });
      if (event.localFile) {
        setLocalFiles((prev) => {
          const exists = prev.some((item) => item.id === event.localFile!.id);
          return exists
            ? prev.map((item) => item.id === event.localFile!.id ? event.localFile! : item)
            : [event.localFile!, ...prev];
        });
      }
      if (event.phase === 'FAILED' && event.error) {
        setTasksError(`下载失败：${event.error}`);
      }
      if (event.phase === 'SAVED') {
        setNotice(`已保存到本地：${event.localFile?.filePath ?? event.task.fileName}`);
      }
    });
    return unsubscribe;
  }, [recordingId]);

  async function confirmDownload(source: RecordingDownloadSource): Promise<void> {
    if (busySourceId) {
      return;
    }
    setBusySourceId(source.sourceId);
    setNotice('');
    setTasksError('');
    try {
      const outcome = await window.musicbridge.startDownload(
        recordingId, source.sourceId, title, artists
      );
      if (!outcome.ok || !outcome.task) {
        setTasksError(`创建下载任务失败：${outcome.error ?? '未知错误'}`);
        return;
      }
      const task = outcome.task;
      setTasks((prev) => {
        const next = prev.filter((item) => item.taskId !== task.taskId);
        next.unshift(task);
        return next;
      });
      setNotice(outcome.started
        ? `已创建下载任务（${task.providerId} · ${task.format}）。`
        : `已有进行中的相同下载任务，未重复创建。`);
      setConfirmingSourceId(null);
      if (!outcome.started && outcome.error) {
        setTasksError(outcome.error);
      }
    } catch (error) {
      setTasksError(`创建下载任务异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusySourceId(null);
    }
  }

  async function cancelTask(taskId: string): Promise<void> {
    setTasksError('');
    try {
      const outcome = await window.musicbridge.cancelDownload(taskId);
      if (!outcome.ok || !outcome.task) {
        setTasksError(`取消失败：${outcome.error ?? '未知错误'}`);
        return;
      }
      setTasks((prev) => prev.map((item) => item.taskId === taskId ? outcome.task! : item));
      setNotice('下载任务已取消，未完成的临时文件已清理。');
    } catch (error) {
      setTasksError(`取消任务异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  async function importFile(): Promise<void> {
    setLocalError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.importLocalFile(recordingId, title, artists);
      if (!outcome.ok) {
        if (outcome.error) {
          setLocalError(formatErrorText({
            kind: outcome.errorCode ?? 'LOCAL_FILE_INVALID',
            message: outcome.error,
            retryable: outcome.retryable
          }, '导入本地文件失败'));
        }
        return;
      }
      if (outcome.file) {
        const file = outcome.file;
        setLocalFiles((prev) => {
          const exists = prev.some((item) => item.id === file.id);
          return exists ? prev.map((item) => item.id === file.id ? file : item) : [file, ...prev];
        });
        setNotice(`已关联本地文件：${file.filePath}`);
      }
    } catch (error) {
      setLocalError(`导入本地文件异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  async function openFolder(fileId: string): Promise<void> {
    setLocalError('');
    try {
      const outcome = await window.musicbridge.openLocalFileFolder(fileId);
      if (!outcome.ok) {
        setLocalError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_FILE_NOT_FOUND', message: outcome.error, retryable: outcome.retryable }, '打开目录失败') : '打开目录失败');
      }
    } catch (error) {
      setLocalError(`打开目录异常：${error instanceof Error ? error.message : String(error)}`);
    }
  }

  async function removeFile(file: LocalFileView, deletePhysical: boolean): Promise<void> {
    const confirmed = window.confirm(
      deletePhysical
        ? `确认删除实际文件？\n${file.filePath}\n\n该操作只删除本机文件并移除关联，不会删除曲库歌曲、收藏或歌单。`
        : `确认仅移除本地文件关联？\n${file.filePath}\n\n文件本身会保留，曲库歌曲、收藏或歌单不受影响。`
    );
    if (!confirmed) {
      return;
    }
    setBusyFileId(file.id);
    setLocalError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.removeLocalFile(file.id, deletePhysical);
      if (!outcome.ok) {
        setLocalError(outcome.error ? formatErrorText({ kind: outcome.errorCode ?? 'LOCAL_SAVE_FAILED', message: outcome.error, retryable: outcome.retryable }, '操作失败') : '操作失败');
        return;
      }
      setLocalFiles((prev) => prev.filter((item) => item.id !== file.id));
      setNotice(deletePhysical ? '已删除本地文件并移除关联。' : '已移除本地文件关联，文件仍保留。');
    } catch (error) {
      setLocalError(`本地文件操作异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setBusyFileId(null);
    }
  }

  async function openPage(url: string): Promise<void> {
    const outcome = await window.musicbridge.openSourcePage(url);
    if (!outcome.ok) {
      setSourcesError(outcome.error ?? '无法打开来源页面');
    }
  }

  return (
    <section className="acquisition-panel">
      <h4>音乐获取与本地文件</h4>
      <p className="hint">
        试听、购买页面与完整文件下载能力分开显示。只有来源明确允许完整下载时才提供获取按钮；
        MusicBridge 不会将试听片段或流媒体地址伪装成完整文件，也不会绕过 DRM 或访问限制。
      </p>
      {notice ? <p className="notice">{notice}</p> : null}

      <div className="acquisition-block">
        <div className="acquisition-head">
          <strong>可用来源能力</strong>
          <button type="button" onClick={() => void loadSources()} disabled={!ready || sourcesLoading}>
            {sourcesLoading ? '查询中…' : '刷新来源'}
          </button>
        </div>
        {sourcesError ? <p className="failure">{sourcesError}</p> : null}
        {sources ? (
          <>
            <div className="capability-list">
              {sources.capabilities.map((capability) => (
                <div className="capability-item" key={capability.capability}>
                  <span className={`tag ${capability.available ? 'status-succeeded' : ''}`}>
                    {CAPABILITY_LABEL[capability.capability] ?? capability.capability}
                  </span>
                  <span className="hint">{capabilityText(capability)}</span>
                  {capability.capability === 'STORE_PAGE' && capability.available && capability.url ? (
                    <button type="button" className="link" onClick={() => void openPage(capability.url!)}>
                      打开商店页面
                    </button>
                  ) : null}
                </div>
              ))}
            </div>

            <h5>完整下载来源</h5>
            {!sources.downloadAvailable ? (
              <p className="skipped">
                不可下载：{sources.downloadUnavailableDetail
                  || DOWNLOAD_REASON_TEXT[sources.downloadUnavailableReason ?? '']
                  || sources.downloadUnavailableReason || '未找到合法完整下载来源'}
                {sources.retryAfterSeconds ? `（建议等待 ${sources.retryAfterSeconds} 秒后重试）` : ''}
              </p>
            ) : sources.downloadSources.length === 0 ? (
              <p className="skipped">后端未返回可用下载来源。</p>
            ) : (
              <div className="source-list">
                {sources.downloadSources.map((source) => {
                  const activeTask = tasks.find((task) =>
                    task.sourceId === source.sourceId
                    && (task.status === 'READY' || task.status === 'RUNNING'));
                  const confirming = confirmingSourceId === source.sourceId;
                  return (
                    <article className="source-card" key={source.sourceId}>
                      <header className="library-head">
                        <span className="library-title">{source.providerName}</span>
                        <span className="tag">完整下载</span>
                        <span className="tag">{source.format}</span>
                        {source.quality ? <span className="tag">{source.quality}</span> : null}
                      </header>
                      <p className="hint">
                        文件：{source.fileName} · 大小：{formatBytes(source.sizeBytes)}
                        {source.artists.length > 0 ? ` · 艺人：${source.artists.join(' / ')}` : ''}
                      </p>
                      <p className="hint">
                        许可：{source.license ?? '未知'}
                        {source.licenseUrl ? (
                          <>
                            {' '}
                            <button type="button" className="link"
                              onClick={() => void openPage(source.licenseUrl!)}>
                              查看许可
                            </button>
                          </>
                        ) : null}
                        {source.pageUrl ? (
                          <>
                            {' '}
                            <button type="button" className="link"
                              onClick={() => void openPage(source.pageUrl!)}>
                              打开来源页面
                            </button>
                          </>
                        ) : null}
                      </p>
                      <div className="actions">
                        <button
                          type="button"
                          disabled={busySourceId !== null || Boolean(activeTask) || !ready}
                          onClick={() => setConfirmingSourceId(source.sourceId)}
                        >
                          {activeTask ? '下载进行中' : busySourceId === source.sourceId ? '创建中…' : '获取到本地'}
                        </button>
                      </div>
                      {confirming ? (
                        <div className="confirm-box">
                          <p>
                            确认从 {source.providerName} 获取「{source.title}」并保存到本地音乐目录？
                            文件将按「艺人/歌曲名」安全命名，不会覆盖已有文件。
                          </p>
                          <div className="actions">
                            <button
                              type="button"
                              disabled={busySourceId !== null}
                              onClick={() => void confirmDownload(source)}
                            >
                              {busySourceId === source.sourceId ? '创建任务中…' : '确认下载'}
                            </button>
                            <button type="button" onClick={() => setConfirmingSourceId(null)}>
                              取消
                            </button>
                          </div>
                        </div>
                      ) : null}
                    </article>
                  );
                })}
              </div>
            )}
          </>
        ) : !sourcesLoading && !sourcesError ? (
          <p className="skipped">尚未查询来源。</p>
        ) : null}
      </div>

      <div className="acquisition-block">
        <div className="acquisition-head">
          <strong>下载任务</strong>
          <button type="button" onClick={() => void loadTasks()} disabled={!ready}>
            刷新任务
          </button>
        </div>
        {tasksError ? <p className="failure">{tasksError}</p> : null}
        {tasks.length === 0 ? (
          <p className="skipped">该歌曲暂无下载任务。</p>
        ) : (
          <div className="download-task-list">
            {tasks.map((task) => {
              const total = task.totalBytes ?? task.expectedSizeBytes;
              const percent = total && total > 0
                ? Math.min(100, Math.round((task.bytesDownloaded / total) * 100))
                : null;
              const active = task.status === 'READY' || task.status === 'RUNNING';
              return (
                <article className="download-task" key={task.taskId}>
                  <header className="library-head">
                    <span className="library-title">{task.fileName}</span>
                    <span className={`tag status-${task.status.toLowerCase()}`}>
                      {TASK_STATUS_LABEL[task.status] ?? task.status}
                    </span>
                    <span className="tag">{task.providerId}</span>
                    <span className="tag">{task.format}</span>
                  </header>
                  <p className="hint">
                    进度：{formatBytes(task.bytesDownloaded)} / {formatBytes(total)}
                    {percent !== null ? `（${percent}%）` : ''}
                    {task.deduplicated ? ' · 复用进行中任务' : ''}
                  </p>
                  {percent !== null ? (
                    <div className="progress-track" aria-label="下载进度">
                      <div className="progress-fill" style={{ width: `${percent}%` }} />
                    </div>
                  ) : null}
                  {task.error ? (
                    <ErrorNotice error={task.error} prefix="任务失败" />
                  ) : task.errorCode || task.errorMessage ? (
                    <p className="failure">
                      失败原因：{task.errorCode ?? 'ERROR'} · {task.errorMessage ?? '未知错误'}
                    </p>
                  ) : null}
                  {active ? (
                    <div className="actions">
                      <button type="button" onClick={() => void cancelTask(task.taskId)}>
                        取消下载
                      </button>
                    </div>
                  ) : null}
                </article>
              );
            })}
          </div>
        )}
      </div>

      <div className="acquisition-block">
        <div className="acquisition-head">
          <strong>该歌曲的本地文件</strong>
          <div className="actions">
            <button type="button" onClick={() => void loadLocalFiles()}>
              检查文件状态
            </button>
            <button type="button" onClick={() => void importFile()}>
              导入已有本地文件
            </button>
          </div>
        </div>
        {localError ? <p className="failure">{localError}</p> : null}
        {localFiles.length === 0 ? (
          <p className="skipped">尚未关联本地文件。可下载合法来源或导入本机已有音频文件。</p>
        ) : (
          <div className="local-file-list">
            {localFiles.map((file) => (
              <article className="local-file-card" key={file.id}>
                <header className="library-head">
                  <span className="library-title">{file.fileName}</span>
                  <span className="tag">{file.format}</span>
                  <span className={`tag ${file.status === 'OK' ? 'status-succeeded' : 'status-failed'}`}>
                    {file.status === 'OK' ? '正常' : file.status === 'MISSING' ? '文件缺失' : '文件已变化'}
                  </span>
                  <span className="tag">{file.managed ? '应用保存' : '本地导入'}</span>
                </header>
                <p className="hint local-path">{file.filePath}</p>
                <p className="hint">
                  大小：{formatBytes(file.sizeBytes)} · 来源：{file.sourceProvider}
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
                    移除关联
                  </button>
                  <button type="button"
                    disabled={busyFileId === file.id}
                    onClick={() => void removeFile(file, true)}>
                    删除实际文件
                  </button>
                </div>
              </article>
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
