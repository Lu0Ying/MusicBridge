const test = require('node:test');
const assert = require('node:assert/strict');

const {
  captureStartBlocker,
  describeCaptureBlocker,
  describeRecognitionOutcome,
  isCaptureActive,
  summarizeRecognizer,
  consentScopeFor,
  nextPollIntervalMs,
  isPollDeadlineReached,
  captureStateForRecognition,
  POLL_START_INTERVAL_MS,
  POLL_MAX_INTERVAL_MS,
  POLL_DEADLINE_MS
} = require('../dist-electron/recognition-policy.js');
const { CaptureConsentStore } = require('../dist-electron/capture/consent.js');
const { mkdtempSync, rmSync } = require('node:fs');
const { tmpdir } = require('node:os');
const { join } = require('node:path');
const {
  analyzePcm,
  encodeWav,
  nominalDurationMs,
  CAPTURE_SAMPLE_RATE,
  WAV_HEADER_BYTES
} = require('../dist-electron/capture/wav.js');

test('未授权时拒绝开始采集', () => {
  assert.equal(
    captureStartBlocker({ consentGranted: false, backendReady: true, authenticated: true, state: 'IDLE' }),
    'CONSENT_REQUIRED'
  );
  assert.match(describeCaptureBlocker('CONSENT_REQUIRED'), /授权/);
});

test('未登录或后端未就绪时拒绝开始采集', () => {
  assert.equal(
    captureStartBlocker({ consentGranted: true, backendReady: true, authenticated: false, state: 'IDLE' }),
    'UNAUTHENTICATED'
  );
  assert.equal(
    captureStartBlocker({ consentGranted: true, backendReady: false, authenticated: true, state: 'IDLE' }),
    'BACKEND_NOT_READY'
  );
});

test('采集进行中不允许重复开始，结束后允许', () => {
  const base = { consentGranted: true, backendReady: true, authenticated: true };
  for (const state of ['REQUESTING', 'CAPTURING', 'UPLOADING']) {
    assert.equal(captureStartBlocker({ ...base, state }), 'ALREADY_ACTIVE');
    assert.equal(isCaptureActive(state), true);
  }
  for (const state of [
    'IDLE',
    'DONE',
    'RECOGNIZING',
    'SUCCEEDED',
    'NO_MATCH',
    'FAILED',
    'TIMEOUT',
    'ERROR'
  ]) {
    assert.equal(captureStartBlocker({ ...base, state }), null);
    assert.equal(isCaptureActive(state), false);
  }
});

test('真实识别 Provider 缺密钥时给出明确阻塞文案', () => {
  const summary = summarizeRecognizer([
    {
      providerId: 'audd',
      capability: 'RECOGNITION',
      enabled: false,
      configReady: false,
      missingConfigItems: ['api-key'],
      runtimeDisabled: false,
      runtimeDisableReason: null
    },
    {
      providerId: 'mock-recognition',
      capability: 'RECOGNITION',
      enabled: true,
      configReady: true,
      missingConfigItems: [],
      runtimeDisabled: false,
      runtimeDisableReason: null
    }
  ]);
  assert.equal(summary.status, 'NO_KEY');
  assert.equal(summary.realProviderReady, false);
  assert.match(summary.message, /未配置识别密钥/);
  assert.match(summary.message, /Mock/);
  assert.equal(summary.mockOnly, true);
});

test('Mock Provider 不被当作真实识别能力', () => {
  const summary = summarizeRecognizer([
    {
      providerId: 'mock-recognition',
      capability: 'RECOGNITION',
      enabled: true,
      configReady: true,
      missingConfigItems: [],
      runtimeDisabled: false,
      runtimeDisableReason: null
    }
  ]);
  assert.equal(summary.status, 'NO_KEY');
  assert.equal(summary.realProviderReady, false);
});

test('已启用且配置完整的真实 Provider 才判定为可用', () => {
  const summary = summarizeRecognizer([
    {
      providerId: 'audd',
      capability: 'RECOGNITION',
      enabled: true,
      configReady: true,
      missingConfigItems: [],
      runtimeDisabled: false,
      runtimeDisableReason: null
    }
  ]);
  assert.equal(summary.status, 'READY');
  assert.deepEqual(summary.realProviderIds, ['audd']);
});

test('Mock Provider 返回的 SUCCEEDED 被标注为非真实识别', () => {
  const mock = describeRecognitionOutcome('SUCCEEDED', 'mock-recognition');
  assert.equal(mock.mockProvider, true);
  assert.equal(mock.blocked, true);
  assert.match(mock.message, /未配置识别密钥/);
  assert.doesNotMatch(mock.message, /成功返回候选/);

  const real = describeRecognitionOutcome('SUCCEEDED', 'audd');
  assert.equal(real.mockProvider, false);
  assert.equal(real.blocked, false);
  assert.match(real.message, /成功返回候选/);

  assert.match(describeRecognitionOutcome('FAILED', 'audd').message, /失败/);
  assert.match(describeRecognitionOutcome('RUNNING', null).message, /处理中/);
});

test('WAV 编码头字段与采样点数一致', () => {
  const frames = CAPTURE_SAMPLE_RATE; // 1 秒
  const pcm = new Float32Array(frames);
  for (let i = 0; i < frames; i += 1) {
    pcm[i] = Math.sin((2 * Math.PI * 440 * i) / CAPTURE_SAMPLE_RATE) * 0.5;
  }
  const wav = encodeWav([pcm], CAPTURE_SAMPLE_RATE);
  assert.equal(wav.toString('latin1', 0, 4), 'RIFF');
  assert.equal(wav.toString('latin1', 8, 12), 'WAVE');
  assert.equal(wav.readUInt16LE(20), 1);
  assert.equal(wav.readUInt16LE(22), 1);
  assert.equal(wav.readUInt32LE(24), CAPTURE_SAMPLE_RATE);
  assert.equal(wav.readUInt16LE(34), 16);
  assert.equal(wav.length, WAV_HEADER_BYTES + frames * 2);
  assert.equal(wav.readUInt32LE(40), frames * 2);
  assert.equal(nominalDurationMs(frames, CAPTURE_SAMPLE_RATE), 1000);
});

test('PCM 分析能区分静音与有声片段', () => {
  const silent = analyzePcm([new Float32Array(CAPTURE_SAMPLE_RATE)]);
  assert.equal(silent.frames, CAPTURE_SAMPLE_RATE);
  assert.equal(silent.rms, 0);
  assert.equal(silent.peak, 0);

  const loud = new Float32Array(CAPTURE_SAMPLE_RATE).fill(0.25);
  const stats = analyzePcm([loud]);
  assert.equal(stats.rms, 0.25);
  assert.equal(stats.peak, 0.25);
});

test('采集授权使用 CAPTURE_LOOPBACK，手动导入仍为 RAW_AUDIO', () => {
  assert.equal(consentScopeFor('capture'), 'CAPTURE_LOOPBACK');
  assert.equal(consentScopeFor('import'), 'RAW_AUDIO');
});

test('撤销授权后本地门禁立即拒绝采集', () => {
  const dir = mkdtempSync(join(tmpdir(), 'mb-consent-'));
  try {
    const store = new CaptureConsentStore(dir);
    assert.equal(store.get().granted, false);
    store.grant();
    assert.equal(store.get().granted, true);
    assert.equal(
      captureStartBlocker({ consentGranted: true, backendReady: true, authenticated: true, state: 'IDLE' }),
      null
    );
    store.revoke();
    const revoked = store.get();
    assert.equal(revoked.granted, false);
    assert.equal(
      captureStartBlocker({
        consentGranted: revoked.granted,
        backendReady: true,
        authenticated: true,
        state: 'IDLE'
      }),
      'CONSENT_REQUIRED'
    );
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('识别轮询按 1 秒起步、3 秒封顶退避，90 秒 deadline 停止', () => {
  const delays = [POLL_START_INTERVAL_MS];
  for (let i = 0; i < 5; i += 1) {
    delays.push(nextPollIntervalMs(delays[delays.length - 1]));
  }
  assert.deepEqual(delays, [1000, 2000, 3000, 3000, 3000, 3000]);
  assert.equal(POLL_START_INTERVAL_MS, 1000);
  assert.equal(POLL_MAX_INTERVAL_MS, 3000);
  assert.equal(POLL_DEADLINE_MS, 90000);
  assert.equal(isPollDeadlineReached(POLL_DEADLINE_MS - 1), false);
  assert.equal(isPollDeadlineReached(POLL_DEADLINE_MS), true);
  assert.equal(isPollDeadlineReached(120000), true);
});

test('识别状态映射：未终结为 RECOGNIZING，DONE 不再是识别终态', () => {
  assert.equal(captureStateForRecognition('PENDING'), 'RECOGNIZING');
  assert.equal(captureStateForRecognition('RUNNING'), 'RECOGNIZING');
  assert.notEqual(captureStateForRecognition('RUNNING'), 'DONE');
  assert.equal(captureStateForRecognition('SUCCEEDED'), 'SUCCEEDED');
  assert.equal(captureStateForRecognition('NO_MATCH'), 'NO_MATCH');
  assert.equal(captureStateForRecognition('FAILED'), 'FAILED');
  assert.equal(captureStateForRecognition('CANCELLED'), 'FAILED');
});

/* ---------------- 上传授权的 scope 是否真的进了请求体 ---------------- */

test('创建授权时 scope 按来源写入请求体：采集 CAPTURE_LOOPBACK，导入 RAW_AUDIO', async () => {
  const { ClipUploader } = require('../dist-electron/clips.js');
  const bodies = [];
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (_url, init) => {
    const body = JSON.parse(init.body);
    bodies.push(body);
    return {
      ok: true,
      status: 201,
      text: async () =>
        JSON.stringify({
          id: 'consent-1',
          scope: body.scope,
          purpose: body.purpose,
          retentionDays: body.retentionDays,
          active: true
        })
    };
  };
  try {
    const uploader = new ClipUploader(
      { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18085', requestTimeoutMs: 5000 }) },
      { getAccessToken: () => 'token', invalidateSession: () => {} },
      () => {}
    );
    const capture = await uploader.createCaptureConsent(1);
    const manual = await uploader.createConsent(7);
    assert.equal(capture.ok, true);
    assert.equal(manual.ok, true);
  } finally {
    globalThis.fetch = originalFetch;
  }
  assert.equal(bodies.length, 2);
  assert.equal(bodies[0].scope, 'CAPTURE_LOOPBACK');
  assert.match(bodies[0].purpose, /系统声音采集/);
  assert.equal(bodies[0].retentionDays, 1);
  assert.equal(bodies[1].scope, 'RAW_AUDIO');
  assert.equal(bodies[1].retentionDays, 7);
});

/* ---------------- 采集控制器：轮询节奏、deadline 与撤销即时停止 ---------------- */

const Module = require('node:module');

/** 用 Module._load 桩替换 electron，避免在纯 Node 测试里启动 Electron 运行时 */
function loadCaptureController(tempDir) {
  const originalLoad = Module._load;
  Module._load = function (request, ...rest) {
    if (request === 'electron') {
      return {
        app: { getPath: () => tempDir },
        ipcMain: { on: () => {} },
        BrowserWindow: function BrowserWindow() {},
        desktopCapturer: { getSources: async () => [] }
      };
    }
    return originalLoad.call(this, request, ...rest);
  };
  try {
    return require('../dist-electron/capture/controller.js').CaptureController;
  } finally {
    Module._load = originalLoad;
  }
}

function recognitionTask(recognitionId, status, providerId, candidates = []) {
  return {
    ok: true,
    statusCode: 200,
    durationMs: 1,
    unauthorized: false,
    error: null,
    task: {
      recognitionId,
      status,
      inputType: 'RAW_AUDIO',
      clipId: null,
      requestedAt: null,
      startedAt: null,
      finishedAt: null,
      expiresAt: null,
      providerId,
      cacheHit: false,
      stale: false,
      externalCalls: 1,
      switches: 0,
      candidates,
      error: null
    }
  };
}

function createControllerForTest(tempDir, getTask) {
  const CaptureController = loadCaptureController(tempDir);
  let granted = false;
  const consent = {
    get: () => ({ granted, grantedAt: granted ? '2026-12-21T00:00:00.000Z' : null, updatedAt: 'x' }),
    grant: () => {
      granted = true;
      return consent.get();
    },
    revoke: () => {
      granted = false;
      return consent.get();
    }
  };
  const queries = [];
  const controller = new CaptureController({
    consent,
    clips: {},
    recognitions: {
      get: async (recognitionId) => {
        queries.push(recognitionId);
        return getTask(recognitionId);
      }
    },
    auth: { getAccessToken: () => 'token' },
    log: () => {},
    broadcast: () => {},
    preloadPath: 'preload.js',
    pageUrl: 'capture.html',
    isDev: false
  });
  return { controller, queries };
}

const TASK_ID = '11111111-2222-3333-4444-555555555555';
const flushMicrotasks = () => new Promise((resolve) => setImmediate(resolve));

test('撤销授权立即停止轮询，并拒绝再次开始采集', async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'mb-controller-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const { controller, queries } = createControllerForTest(dir, (id) => recognitionTask(id, 'RUNNING', 'mock-recognition'));
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  controller.grantConsent();
  controller.startPolling(TASK_ID);
  t.mock.timers.tick(POLL_START_INTERVAL_MS);
  await flushMicrotasks();
  assert.equal(queries.length, 1);
  assert.equal(controller.getStatus().state, 'RECOGNIZING');

  await controller.revokeConsent();
  const revoked = controller.getStatus();
  assert.equal(revoked.consentGranted, false);
  assert.equal(revoked.state, 'IDLE');
  assert.match(revoked.message, /撤销采集授权/);

  t.mock.timers.tick(POLL_DEADLINE_MS);
  await flushMicrotasks();
  assert.equal(queries.length, 1, '撤销授权后不应继续轮询');

  const started = await controller.start();
  assert.equal(started.state, 'ERROR');
  assert.equal(started.error.kind, 'CONSENT_REQUIRED');
  controller.dispose();
});

test('轮询到达 90 秒 deadline 停止并提示超时，任务记录保留可继续查询', async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'mb-controller-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const { controller, queries } = createControllerForTest(dir, (id) => recognitionTask(id, 'RUNNING', 'mock-recognition'));
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  controller.grantConsent();
  controller.startPolling(TASK_ID);
  for (let i = 0; i < 60 && controller.getStatus().state !== 'TIMEOUT'; i += 1) {
    t.mock.timers.tick(POLL_MAX_INTERVAL_MS);
    await flushMicrotasks();
  }
  const timedOut = controller.getStatus();
  assert.equal(timedOut.state, 'TIMEOUT');
  assert.match(timedOut.message, /识别超时/);
  assert.match(timedOut.message, /任务 ID/);
  assert.equal(timedOut.recognition.recognitionId, TASK_ID);
  assert.equal(timedOut.recognition.status, 'RUNNING');

  const callsAtTimeout = queries.length;
  t.mock.timers.tick(POLL_DEADLINE_MS);
  await flushMicrotasks();
  assert.equal(queries.length, callsAtTimeout, '到达 deadline 后应停止自动轮询');

  const refreshed = await controller.refreshTask();
  assert.equal(queries.length, callsAtTimeout + 1, '重开面板后仍可凭任务 ID 手动查询');
  assert.equal(refreshed.recognition.recognitionId, TASK_ID);
  assert.equal(refreshed.state, 'TIMEOUT');
  controller.dispose();
});

test('识别成功即进入 SUCCEEDED 并停止轮询，Mock 结果仍标注为非真实识别', async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'mb-controller-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const candidate = {
    candidateId: 'c1',
    title: '晴天',
    artists: ['周杰伦'],
    album: null,
    durationMs: 269000,
    candidateReleaseHint: null,
    confidence: 0.9,
    externalIds: {},
    recordingId: null
  };
  const { controller, queries } = createControllerForTest(dir, (id) =>
    recognitionTask(id, 'SUCCEEDED', 'mock-recognition', [candidate])
  );
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  controller.grantConsent();
  controller.startPolling(TASK_ID);
  t.mock.timers.tick(POLL_START_INTERVAL_MS);
  await flushMicrotasks();
  const succeeded = controller.getStatus();
  assert.equal(succeeded.state, 'SUCCEEDED');
  assert.equal(succeeded.recognition.mockProvider, true);
  assert.match(succeeded.message, /Mock Provider/);
  assert.equal(succeeded.recognition.candidates.length, 1);

  t.mock.timers.tick(POLL_DEADLINE_MS);
  await flushMicrotasks();
  assert.equal(queries.length, 1, '识别终态后不再轮询');
  controller.dispose();
});

test('10 秒 Loopback 片段满足 AudD 12 秒上限，手动上传超 12 秒给出识别提示但不改变片段契约', () => {
  const { inspectClipFile } = require('../dist-electron/clips.js');
  const dir = mkdtempSync(join(tmpdir(), 'mb-clip-boundary-'));
  try {
    const tenSec = join(dir, 'ten.wav');
    const thirteenSec = join(dir, 'thirteen.wav');
    require('node:fs').writeFileSync(tenSec,
      encodeWav([new Float32Array(CAPTURE_SAMPLE_RATE * 10)], CAPTURE_SAMPLE_RATE));
    require('node:fs').writeFileSync(thirteenSec,
      encodeWav([new Float32Array(CAPTURE_SAMPLE_RATE * 13)], CAPTURE_SAMPLE_RATE));

    const safe = inspectClipFile(tenSec);
    const long = inspectClipFile(thirteenSec);

    assert.equal(safe.accepted, true);
    assert.equal(safe.durationMs, 10000);
    assert.ok(safe.durationMs <= 12000, '10 秒 Loopback 采集必须满足 AudD 12 秒上限');
    assert.equal(safe.notes.some((n) => n.includes('12 秒')), false);

    assert.equal(long.accepted, true, '超过 12 秒仍保持原有 5 分钟片段契约，不拦截上传');
    assert.equal(long.durationMs, 13000);
    assert.ok(long.notes.some((n) => n.includes('AudD 识别上限 12 秒')),
      '手动上传超 12 秒必须给出识别用途提示');
  } finally {
    require('node:fs').rmSync(dir, { recursive: true, force: true });
  }
});
