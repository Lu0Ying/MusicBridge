import type { ClipRecord, ClipSelection, ConsentRecord, RuntimeStatus } from '../types';
import { formatBytes, formatTime, STATE_LABEL } from '../lib/format';
import { canCreateConsent, canUpload } from '../../electron/recognition-policy';

export interface ClipSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  busy: string;
  clipBusy: string;
  retentionDays: string;
  clipSelection: ClipSelection | null;
  consent: ConsentRecord | null;
  clipResult: ClipRecord | null;
  clipError: string;
  onRetentionDaysChange: (value: string) => void;
  onSelectClip: () => void;
  onCreateConsent: () => void;
  onUploadClip: () => void;
}

/** 文件导入（上传前置）：本地预检、上传授权与 /clips 上传 */
export function ClipSection(props: ClipSectionProps): JSX.Element {
  const {
    authenticated,
    backendReady,
    state,
    busy,
    clipBusy,
    retentionDays,
    clipSelection,
    consent,
    clipResult,
    clipError,
    onRetentionDaysChange,
    onSelectClip,
    onCreateConsent,
    onUploadClip
  } = props;

  return (
    <section>
      <h2>文件导入（上传前置）</h2>
      <p className="hint">
        仅支持 MP3 / M4A / WAV / FLAC / OGG，单文件实际字节 ≤ 25 MB、时长 ≤ 5 分钟。客户端预检只做提示，
        不代表服务端已接受，也不代表「已可识别」；是否可用完全由服务端判定。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先在上方「本机会话」登录后再创建授权与上传。</p> : null}
      {!backendReady ? (
        <p className="failure">
          后端未连接（{STATE_LABEL[state]}）：本地文件选择与预检仍可用，但创建授权、上传与识曲需后端就绪后操作。
        </p>
      ) : null}

      <div className="actions">
        <button type="button" onClick={() => onSelectClip()} disabled={busy !== '' || clipBusy !== ''}>
          {clipBusy === 'select' ? '选择中…' : '选择音频文件'}
        </button>
      </div>

      {clipSelection ? (
        <>
          <dl className="facts">
            <div>
              <dt>文件名</dt>
              <dd>{clipSelection.fileName}</dd>
            </div>
            <div>
              <dt>格式 / 扩展名</dt>
              <dd>
                {clipSelection.format ?? '不支持'} · {clipSelection.extension || '（无）'}
              </dd>
            </div>
            <div>
              <dt>文件大小</dt>
              <dd>{formatBytes(clipSelection.sizeBytes)}（上限 25 MB）</dd>
            </div>
            <div>
              <dt>容器时长（客户端）</dt>
              <dd>
                {clipSelection.durationMs !== null
                  ? `${clipSelection.durationMs} ms`
                  : '未能读取，将不发送 durationMs'}
              </dd>
            </div>
            <div>
              <dt>客户端预检</dt>
              <dd>{clipSelection.accepted ? '通过（仅提示，最终以服务端判定为准）' : '已拦截，不可上传'}</dd>
            </div>
          </dl>
          {clipSelection.reasons.map((reason) => (
            <p className="failure" key={reason}>
              {reason}
            </p>
          ))}
          {clipSelection.notes.map((note) => (
            <p className="warning" key={note}>
              {note}
            </p>
          ))}
        </>
      ) : (
        <p className="skipped">尚未选择文件</p>
      )}

      <div className="field">
        <label htmlFor="retention-days">保留天数</label>
        <input
          id="retention-days"
          type="number"
          min={1}
          max={365}
          value={retentionDays}
          onChange={(event) => onRetentionDaysChange(event.target.value)}
          disabled={!authenticated || clipBusy !== ''}
        />
        <button
          type="button"
          onClick={() => onCreateConsent()}
          disabled={!canCreateConsent({ backendReady, authenticated }, busy !== '', clipBusy !== '')}
        >
          {clipBusy === 'consent' ? '创建中…' : '创建上传授权（RAW_AUDIO）'}
        </button>
      </div>

      {consent ? (
        <dl className="facts">
          <div>
            <dt>授权 ID</dt>
            <dd>{consent.id}</dd>
          </div>
          <div>
            <dt>scope</dt>
            <dd>{consent.scope}</dd>
          </div>
          <div>
            <dt>授权有效期</dt>
            <dd>{consent.expiresAt ? formatTime(consent.expiresAt) : '未设置到期时间（撤销前有效）'}</dd>
          </div>
          <div>
            <dt>保留天数</dt>
            <dd>{consent.retentionDays} 天</dd>
          </div>
          <div>
            <dt>状态</dt>
            <dd>{consent.active ? '有效' : '不可用'}</dd>
          </div>
        </dl>
      ) : (
        <p className="skipped">尚未创建有效授权，不满足上传前置条件。</p>
      )}

      <div className="actions">
        <button
          type="button"
          onClick={() => onUploadClip()}
          disabled={
            !canUpload({
              backendReady,
              authenticated,
              busy: busy !== '',
              clipBusy: clipBusy !== '',
              consentActive: consent?.active === true,
              selectionAccepted: clipSelection?.accepted === true
            })
          }
        >
          {clipBusy === 'upload' ? '上传中…' : '上传（POST /api/v1/clips）'}
        </button>
      </div>

      {clipResult ? (
        <dl className="facts">
          <div>
            <dt>clipId</dt>
            <dd>{clipResult.clipId}</dd>
          </div>
          <div>
            <dt>格式 / 类型</dt>
            <dd>
              {clipResult.format} · {clipResult.contentType}
            </dd>
          </div>
          <div>
            <dt>大小</dt>
            <dd>{formatBytes(clipResult.sizeBytes)}</dd>
          </div>
          <div>
            <dt>服务端实测时长</dt>
            <dd>{clipResult.durationMs} ms</dd>
          </div>
          <div>
            <dt>到期时间</dt>
            <dd>{clipResult.expiresAt ? formatTime(clipResult.expiresAt) : '—'}</dd>
          </div>
          <div>
            <dt>状态</dt>
            <dd>{clipResult.status}</dd>
          </div>
        </dl>
      ) : null}

      {clipError ? <p className="failure">{clipError}</p> : null}
      <p className="hint">
        文件路径与令牌只保留在主进程；上传由主进程以 multipart/form-data 转发并附加 Bearer 头，
        `durationMs` 为可选的容器时长提示，读取失败时不传。若后端尚未提供该接口，界面会如实提示「未上传」。
      </p>
    </section>
  );
}
