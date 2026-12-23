import { ErrorNotice } from './ErrorNotice';
import type {
  RecognitionConfirmResult,
  RecognitionSubmitResult,
  RecognitionTask,
  RuntimeStatus
} from '../types';
import {
  formatConfidence,
  formatDurationMs,
  formatExternalIds,
  formatTime,
  POLL_MAX_ATTEMPTS,
  POLL_MAX_DURATION_MS,
  RECOGNITION_STATUS_LABEL,
  STATE_LABEL
} from '../lib/format';
import {
  canConfirmCandidate,
  canQueryTask,
  canSubmitRecognition,
  isMockProvider,
  shouldShowStaleRecognition
} from '../../electron/recognition-policy';

export interface RecognitionSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  clipId: string;
  consentId: string;
  taskIdInput: string;
  submitting: boolean;
  submit: RecognitionSubmitResult | null;
  task: RecognitionTask | null;
  error: string;
  notice: string;
  polling: boolean;
  pollProgress: number;
  selectedCandidateId: string | null;
  confirming: boolean;
  confirmResult: RecognitionConfirmResult | null;
  onClipIdChange: (value: string) => void;
  onConsentIdChange: (value: string) => void;
  onTaskIdChange: (value: string) => void;
  onSubmit: () => void;
  onQueryTask: () => void;
  onStopPolling: () => void;
  onSelectCandidate: (candidateId: string) => void;
  onConfirm: () => void;
}

/** 识曲：提交任务、有界轮询、候选确认 */
export function RecognitionSection(props: RecognitionSectionProps): JSX.Element {
  const {
    authenticated,
    backendReady,
    state,
    clipId,
    consentId,
    taskIdInput,
    submitting,
    submit,
    task,
    error,
    notice,
    polling,
    pollProgress,
    selectedCandidateId,
    confirming,
    confirmResult,
    onClipIdChange,
    onConsentIdChange,
    onTaskIdChange,
    onSubmit,
    onQueryTask,
    onStopPolling,
    onSelectCandidate,
    onConfirm
  } = props;

  const mockTask = task !== null && (task.mock === true || isMockProvider(task.providerId));
  const alreadyConfirmed =
    confirmResult !== null && selectedCandidateId !== null && confirmResult.candidateId === selectedCandidateId;

  return (
    <section>
      <h2>识曲（Phase 1.4）</h2>
      <p className="hint">
        用上一步上传得到的 clipId 与有效 consentId 提交识曲任务，随后由渲染进程发起<b>有界轮询</b>（最多 60 次 /
        65 秒，终态或连续网络错误即停止）。真实识曲 Provider 尚未接入，本地联调结果来自 Mock Provider，
        界面会明确标注「Mock 结果」。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先在上方「本机会话」登录。</p> : null}
      {!backendReady ? (
        <p className="failure">
          后端未连接（{STATE_LABEL[state]}）：识曲提交与任务查询入口已停用，请先启动后端并等待「已就绪」。
        </p>
      ) : null}

      <div className="field">
        <label htmlFor="recognition-clip-id">clipId</label>
        <input
          id="recognition-clip-id"
          value={clipId}
          spellCheck={false}
          onChange={(event) => onClipIdChange(event.target.value)}
          disabled={!authenticated || !backendReady || polling}
        />
      </div>
      <div className="field">
        <label htmlFor="recognition-consent-id">consentId</label>
        <input
          id="recognition-consent-id"
          value={consentId}
          spellCheck={false}
          onChange={(event) => onConsentIdChange(event.target.value)}
          disabled={!authenticated || !backendReady || polling}
        />
      </div>
      <div className="actions">
        <button
          type="button"
          onClick={() => onSubmit()}
          disabled={
            !canSubmitRecognition({
              backendReady,
              authenticated,
              submitting,
              polling,
              clipId,
              consentId
            })
          }
        >
          {submitting ? '提交中…' : '提交识曲（POST /api/v1/recognitions）'}
        </button>
      </div>

      <div className="field">
        <label htmlFor="recognition-task-id">任务 ID</label>
        <input
          id="recognition-task-id"
          value={taskIdInput}
          spellCheck={false}
          placeholder="recognitionId"
          onChange={(event) => onTaskIdChange(event.target.value)}
          disabled={!authenticated || !backendReady || polling}
        />
        <button
          type="button"
          onClick={() => onQueryTask()}
          disabled={!canQueryTask({ backendReady, authenticated }, taskIdInput, polling)}
        >
          查询已有任务
        </button>
      </div>
      <p className="hint">
        最近一次任务 ID 保存在本机 localStorage（不含令牌），刷新页面或重开应用后会自动凭它查询已有任务。
      </p>

      {submit ? (
        <dl className="facts">
          <div>
            <dt>本次提交</dt>
            <dd>
              {submit.status} · deduplicated={String(submit.deduplicated)} · 建议轮询 {submit.pollAfterMs} ms
            </dd>
          </div>
          <div>
            <dt>任务请求时间</dt>
            <dd>{submit.requestedAt ? formatTime(submit.requestedAt) : '—'}</dd>
          </div>
          <div>
            <dt>任务到期时间</dt>
            <dd>{submit.expiresAt ? formatTime(submit.expiresAt) : '—'}</dd>
          </div>
        </dl>
      ) : null}

      {task ? (
        <div className="probe">
          {shouldShowStaleRecognition(backendReady, task !== null) ? (
            <p className="failure">
              后端未连接：以下是断开前的查询结果，不代表当前任务状态，也不会自动刷新。
            </p>
          ) : null}
          <h3>
            任务状态{' '}
            <span className={`status-pill status-${task.status.toLowerCase()}`}>
              {RECOGNITION_STATUS_LABEL[task.status]}
            </span>
          </h3>
          {mockTask ? (
            <div className="failure mock-banner">
              <strong>MOCK 示例</strong> · <strong>非真实识别结果</strong>
              <div>
                Mock 示例数据（providerId = {task.providerId}）：以下候选是 MockRecognitionProvider
                返回的固定示例，与上传音频内容无关，不是真实识曲结果，不可作为识曲效果验收。
              </div>
            </div>
          ) : null}
          <dl className="facts">
            <div>
              <dt>recognitionId</dt>
              <dd>{task.recognitionId}</dd>
            </div>
            <div>
              <dt>providerId</dt>
              <dd>{task.providerId ?? '无（无候选或缓存回退）'}</dd>
            </div>
            <div>
              <dt>inputType / 缓存</dt>
              <dd>
                {task.inputType} · cacheHit={String(task.cacheHit)} · stale=
                {String(task.stale)}
              </dd>
            </div>
            <div>
              <dt>外部调用 / 切换</dt>
              <dd>
                {task.externalCalls} / {task.switches}
              </dd>
            </div>
            <div>
              <dt>请求 / 开始 / 结束</dt>
              <dd>
                {task.requestedAt ? formatTime(task.requestedAt) : '—'} ·{' '}
                {task.startedAt ? formatTime(task.startedAt) : '—'} ·{' '}
                {task.finishedAt ? formatTime(task.finishedAt) : '—'}
              </dd>
            </div>
          </dl>

          {polling ? (
            <p className="skipped">
              处理中… 已发起第 {pollProgress} 次查询（上限 {POLL_MAX_ATTEMPTS} 次 /{' '}
              {POLL_MAX_DURATION_MS / 1000} 秒）
              <button type="button" className="inline-button" onClick={onStopPolling}>
                停止轮询
              </button>
            </p>
          ) : null}

          {task.status === 'NO_MATCH' ? (
            <p className="skipped">
              无匹配：Provider 未返回任何候选。这是终态而非错误（error 为空），10 分钟后可重新提交识别。
            </p>
          ) : null}

          {task.status === 'FAILED' || task.status === 'CANCELLED' ? (
            task.error ? (
              <ErrorNotice
                error={task.error}
                prefix={task.status === 'CANCELLED' ? '任务已取消' : '任务失败'}
                onRetry={task.error.retryable ? onSubmit : undefined}
                retryLabel="重新提交识别"
              />
            ) : (
              <p className="failure">任务已结束：{RECOGNITION_STATUS_LABEL[task.status]}，无错误详情。</p>
            )
          ) : null}

          {task.status === 'SUCCEEDED' ? (
            task.candidates.length === 0 ? (
              <p className="warning">任务为 SUCCEEDED 但未返回候选，数据异常，已按原样展示，不做补造。</p>
            ) : (
              <div className="candidates">
                <h4>候选结果（{task.candidates.length}）</h4>
                {task.candidates.map((candidate) => (
                  <label
                    key={candidate.candidateId}
                    className={`candidate${
                      selectedCandidateId === candidate.candidateId ? ' candidate-selected' : ''
                    }`}
                  >
                    <input
                      type="radio"
                      name="recognition-candidate"
                      checked={selectedCandidateId === candidate.candidateId}
                      onChange={() => onSelectCandidate(candidate.candidateId)}
                    />
                    <span className="candidate-body">
                      <span className="candidate-title">
                        {mockTask ? <span className="mock-badge">MOCK 示例</span> : null}
                        {candidate.title}
                        {candidate.recordingId ? '（已关联 Recording）' : ''}
                      </span>
                      <span className={`candidate-meta${mockTask ? ' candidate-mock-meta' : ''}`}>
                        {mockTask ? '示例数据，非真实识别 · ' : ''}艺人：
                        {candidate.artists.length > 0 ? candidate.artists.join(' / ') : '—'} · 专辑：
                        {candidate.album ?? '—'} · 时长：{formatDurationMs(candidate.durationMs)}
                      </span>
                      <span className="candidate-meta">
                        匹配度：{formatConfidence(candidate.confidence)} · 发行提示：
                        {candidate.candidateReleaseHint ?? '—'}
                      </span>
                      <span className="candidate-meta">外部标识：{formatExternalIds(candidate.externalIds)}</span>
                      <span className="candidate-meta">candidateId：{candidate.candidateId}</span>
                    </span>
                  </label>
                ))}
                <div className="actions">
                  <button
                    type="button"
                    onClick={() => onConfirm()}
                    disabled={
                      !canConfirmCandidate({
                        backendReady,
                        status: task.status,
                        providerId: task.providerId,
                        selectedCandidateId,
                        confirming,
                        alreadyConfirmed
                      })
                    }
                  >
                    {confirming
                      ? '确认中…'
                      : mockTask
                        ? 'Mock 结果禁止入库'
                        : alreadyConfirmed
                          ? '该候选已确认'
                          : '确认并加入曲库'}
                  </button>
                </div>
                {mockTask ? (
                  <p className="failure">
                    Mock 示例结果默认禁止确认入库，避免示例数据污染正式曲库；如需验证确认流程，请使用隔离测试账号或真实
                    Provider。
                  </p>
                ) : null}
                <p className="hint">
                  确认由主进程调用 <code>POST /api/v1/recognitions/{'{recognitionId}'}/confirm</code>；
                  确认期间按钮禁用，后端对重复确认幂等返回同一 recordingId，不会重复入库。
                </p>
              </div>
            )
          ) : null}

          {confirmResult ? (
            <dl className="facts">
              <div>
                <dt>确认结果</dt>
                <dd>
                  recordingId={confirmResult.recordingId} · addedToLibrary=
                  {String(confirmResult.addedToLibrary)}
                </dd>
              </div>
              <div>
                <dt>确认时间</dt>
                <dd>{confirmResult.confirmedAt ? formatTime(confirmResult.confirmedAt) : '—'}</dd>
              </div>
            </dl>
          ) : null}
        </div>
      ) : (
        <p className="skipped">尚未提交或查询识曲任务。</p>
      )}

      {notice ? <p className="notice">{notice}</p> : null}
      {error ? <p className="failure">{error}</p> : null}
    </section>
  );
}
