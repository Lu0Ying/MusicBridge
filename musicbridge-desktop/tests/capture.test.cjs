const test = require('node:test');
const assert = require('node:assert/strict');

const {
  captureStartBlocker,
  describeCaptureBlocker,
  describeRecognitionOutcome,
  isCaptureActive,
  summarizeRecognizer
} = require('../dist-electron/recognition-policy.js');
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
  for (const state of ['IDLE', 'DONE', 'ERROR']) {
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
