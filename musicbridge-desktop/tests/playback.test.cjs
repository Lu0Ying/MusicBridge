const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const { PlaybackController } = require('../dist-electron/playback.js');
const { LocalMusicStore } = require('../dist-electron/local-music-store.js');

const RECORDING_ID = '53846f0a-2cb9-4946-b057-3ba62a04421f';
const OTHER_ID = '2cb9b057-46f0-4a2c-b946-53846f0a2cb9';

function tempDir(prefix) {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

function wavBytes(size = 64) {
  const bytes = Buffer.alloc(size);
  for (let i = 0; i < size; i += 1) {
    bytes[i] = i % 251;
  }
  return bytes;
}

function makeRecord(overrides = {}) {
  return {
    id: '11111111-1111-4111-8111-111111111111',
    recordingId: RECORDING_ID,
    title: '本地测试曲',
    artists: ['测试艺人'],
    fileName: 'test.wav',
    filePath: overrides.filePath ?? '',
    format: 'wav',
    sizeBytes: 64,
    durationMs: 1000,
    sourceProvider: 'LOCAL_FILE',
    license: 'USER_PROVIDED',
    licenseUrl: null,
    pageUrl: null,
    taskId: null,
    addedAt: '2026-12-26T08:00:00.000Z',
    managed: false,
    ...overrides
  };
}

function makeController(overrides = {}) {
  const userData = tempDir('mb-playback-user-');
  const localStore = new LocalMusicStore(userData);
  const logs = [];
  const store = { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 }) };
  const auth = { getAccessToken: () => 'local-device', invalidateSession: () => {} };
  const controller = new PlaybackController(store, auth, localStore, (message) => logs.push(message));
  return { controller, localStore, logs, ...overrides };
}

test('播放器解析：本地导入音频返回 app:// 本地协议地址并支持 Range 读取', async () => {
  const { controller, localStore } = makeController();
  const dir = tempDir('mb-playback-file-');
  const filePath = path.join(dir, 'test.wav');
  const bytes = wavBytes(64);
  fs.writeFileSync(filePath, bytes);
  localStore.addFile(makeRecord({ filePath }));

  const outcome = await controller.resolve(RECORDING_ID);
  assert.equal(outcome.ok, true);
  assert.equal(outcome.kind, 'LOCAL');
  assert.match(outcome.url, /^app:\/\/musicbridge-local\/53846f0a-2cb9-4946-b057-3ba62a04421f\?/);
  assert.equal(outcome.title, '本地测试曲');
  assert.deepEqual(outcome.artists, ['测试艺人']);
  assert.equal(outcome.fileName, 'test.wav');
  assert.equal(JSON.stringify(outcome).includes(filePath), false, '渲染层投影不得包含绝对路径');

  const full = await controller.handleLocalProtocolRequest(new Request(outcome.url));
  assert.equal(full.status, 200);
  assert.equal(full.headers.get('content-type'), 'audio/wav');
  assert.equal(full.headers.get('accept-ranges'), 'bytes');
  assert.deepEqual(Buffer.from(await full.arrayBuffer()), bytes);

  const partial = await controller.handleLocalProtocolRequest(
    new Request(outcome.url, { headers: { Range: 'bytes=4-9' } })
  );
  assert.equal(partial.status, 206);
  assert.equal(partial.headers.get('content-range'), 'bytes 4-9/64');
  assert.equal(partial.headers.get('content-length'), '6');
  assert.deepEqual(Buffer.from(await partial.arrayBuffer()), bytes.subarray(4, 10));

  const suffix = await controller.handleLocalProtocolRequest(
    new Request(outcome.url, { headers: { Range: 'bytes=-4' } })
  );
  assert.equal(suffix.status, 206);
  assert.equal(suffix.headers.get('content-range'), 'bytes 60-63/64');
  assert.deepEqual(Buffer.from(await suffix.arrayBuffer()), bytes.subarray(60));

  const invalid = await controller.handleLocalProtocolRequest(
    new Request(outcome.url, { headers: { Range: 'bytes=100-200' } })
  );
  assert.equal(invalid.status, 416);
  assert.equal(invalid.headers.get('content-range'), 'bytes */64');
});

test('播放器解析：本地文件被移动或删除时返回明确提示，不静默失败', async () => {
  const { controller, localStore } = makeController();
  const missingPath = path.join(tempDir('mb-playback-missing-'), 'deleted.mp3');
  localStore.addFile(makeRecord({ filePath: missingPath, fileName: 'deleted.mp3', format: 'mp3' }));

  const outcome = await controller.resolve(RECORDING_ID);
  assert.equal(outcome.ok, false);
  assert.equal(outcome.errorCode, 'LOCAL_FILE_MISSING');
  assert.match(outcome.message, /找不到本地文件「deleted\.mp3」/);
  assert.match(outcome.message, /已被移动或删除/);
  assert.equal(outcome.url, null);

  const missingRequest = await controller.handleLocalProtocolRequest(
    new Request(`app://musicbridge-local/${RECORDING_ID}`)
  );
  assert.equal(missingRequest.status, 404);
  assert.equal(missingRequest.headers.get('x-playback-error'), 'LOCAL_FILE_MISSING');
});

test('播放器解析：在线试听按后端合规结果映射提示，本地导入错误与合规限制不绕过', async () => {
  const originalFetch = global.fetch;
  try {
    const calls = [];
    let responseBody = { available: false, reason: 'LOCAL_FILE_ONLY' };
    let status = 200;
    global.fetch = async (url) => {
      calls.push(url);
      return new Response(JSON.stringify(responseBody), {
        status,
        headers: { 'Content-Type': 'application/json' }
      });
    };
    const { controller } = makeController();

    const localOnly = await controller.resolve(RECORDING_ID);
    assert.equal(localOnly.ok, false);
    assert.equal(localOnly.errorCode, 'LOCAL_FILE_MISSING');
    assert.match(localOnly.message, /未找到该歌曲对应的本地文件/);
    assert.equal(calls[0], `http://127.0.0.1:18080/api/v1/library/recordings/${RECORDING_ID}/preview`);

    responseBody = { available: false, reason: 'TERMS_UNVERIFIED' };
    const unverified = await controller.resolve(RECORDING_ID);
    assert.equal(unverified.ok, false);
    assert.equal(unverified.errorCode, 'TERMS_UNVERIFIED');
    assert.match(unverified.message, /试听合规条件/);

    responseBody = { available: false, reason: 'NO_PREVIEW_FOUND' };
    const noPreview = await controller.resolve(RECORDING_ID);
    assert.equal(noPreview.ok, false);
    assert.equal(noPreview.errorCode, 'NO_PREVIEW_FOUND');
    assert.match(noPreview.message, /没有可用的在线试听地址/);

    status = 500;
    responseBody = { code: 'ERROR' };
    const serverError = await controller.resolve(RECORDING_ID);
    assert.equal(serverError.ok, false);
    assert.equal(serverError.errorCode, 'HTTP_500');
    assert.equal(serverError.retryable, true);
  } finally {
    global.fetch = originalFetch;
  }
});

test('播放器解析：在线试听可用时只返回 app:// 地址并由主进程代理流', async () => {
  const originalFetch = global.fetch;
  try {
    const calls = [];
    global.fetch = async (url, init = {}) => {
      calls.push({ url: String(url), headers: init.headers ?? {} });
      if (String(url).endsWith('/preview')) {
        return new Response(JSON.stringify({
          available: true,
          source: 'ITUNES',
          region: 'TW',
          durationSeconds: 30,
          mimeType: 'audio/mp4',
          streamUrl: `/api/v1/library/recordings/${RECORDING_ID}/preview/stream`,
          expiresAt: new Date(Date.now() + 15 * 60 * 1000).toISOString(),
          license: 'STREAMING_PREVIEW_ONLY',
          downloadAllowed: false
        }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      return new Response('abcd', {
        status: 206,
        headers: {
          'Content-Type': 'audio/mp4',
          'Content-Length': '4',
          'Content-Range': 'bytes 0-3/30'
        }
      });
    };
    const { controller } = makeController();

    const outcome = await controller.resolve(RECORDING_ID);
    assert.equal(outcome.ok, true);
    assert.equal(outcome.kind, 'ONLINE');
    assert.equal(outcome.source, 'ITUNES');
    assert.equal(outcome.durationSeconds, 30);
    assert.equal(outcome.downloadAllowed, false);
    assert.match(outcome.url, /^app:\/\/musicbridge-playback\//);
    assert.equal(JSON.stringify(outcome).includes('/api/v1/'), false, '渲染层不得拿到后端路径');

    const stream = await controller.handleOnlineProtocolRequest(
      new Request(outcome.url, { headers: { Range: 'bytes=0-3' } })
    );
    assert.equal(stream.status, 206);
    assert.equal(stream.headers.get('content-range'), 'bytes 0-3/30');
    assert.equal(stream.headers.get('cache-control'), 'no-store');
    assert.equal(await stream.text(), 'abcd');
    const upstream = calls.find((call) => call.url.endsWith('/preview/stream'));
    assert.ok(upstream, '主进程应代理后端试听流');
    assert.equal(upstream.headers.Authorization, 'Bearer local-device');
    assert.equal(upstream.headers.Range, 'bytes=0-3');

    controller.stop(RECORDING_ID);
    const afterStop = await controller.handleOnlineProtocolRequest(new Request(outcome.url));
    assert.equal(afterStop.status, 410);
  } finally {
    global.fetch = originalFetch;
  }
});

test('播放器解析：后端返回绝对流地址时拒绝，不代理任意 URL', async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async () => new Response(JSON.stringify({
      available: true,
      source: 'ITUNES',
      streamUrl: 'https://evil.example.com/audio.m4a',
      downloadAllowed: false
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    const { controller } = makeController();
    const outcome = await controller.resolve(RECORDING_ID);
    assert.equal(outcome.ok, false);
    assert.equal(outcome.errorCode, 'INVALID_RESPONSE');
  } finally {
    global.fetch = originalFetch;
  }
});

test('播放器退出清理：dispose 清空描述符并记录日志', async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async () => new Response(JSON.stringify({
      available: true,
      source: 'ITUNES',
      streamUrl: `/api/v1/library/recordings/${RECORDING_ID}/preview/stream`,
      downloadAllowed: false
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    const { controller, logs } = makeController();
    const outcome = await controller.resolve(RECORDING_ID);
    assert.equal(outcome.ok, true);
    controller.dispose();
    assert.ok(logs.includes('播放器资源已释放'));
    const afterDispose = await controller.handleOnlineProtocolRequest(new Request(outcome.url));
    assert.equal(afterDispose.status, 410);
  } finally {
    global.fetch = originalFetch;
  }
});
