const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { RecognitionClient } = require('../dist-electron/recognitions.js');
const { LocalMusicStore } = require('../dist-electron/local-music-store.js');
const { LocalMusicService } = require('../dist-electron/local-music.js');
const { DownloadManager } = require('../dist-electron/downloads.js');

const RECORDING_ID = '22222222-2222-4222-8222-222222222222';
const SOURCE_ID = 'src-token-1';
const TASK_ID = '33333333-3333-4333-8333-333333333333';

function makeClient(handler) {
  const calls = [];
  const store = { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 }) };
  const auth = {
    getAccessToken: () => 'token-1',
    invalidated: false,
    invalidateSession() { this.invalidated = true; }
  };
  const client = new RecognitionClient(store, auth, () => {});
  global.fetch = async (url, options) => {
    const body = options.body ? JSON.parse(options.body) : null;
    calls.push({ url, method: options.method, body });
    return handler(url, options.method, body);
  };
  return { client, calls, auth };
}

const taskJson = (overrides = {}) => ({
  taskId: TASK_ID,
  recordingId: RECORDING_ID,
  providerId: 'archiveorg',
  sourceId: SOURCE_ID,
  fileName: 'song.mp3',
  format: 'MP3',
  mimeType: 'audio/mpeg',
  expectedSizeBytes: 128,
  bytesDownloaded: 0,
  totalBytes: 128,
  license: 'CC BY 4.0',
  licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
  pageUrl: 'https://archive.org/details/item-1',
  status: 'READY',
  errorCode: null,
  errorMessage: null,
  deduplicated: false,
  createdAt: '2026-12-24T10:00:00Z',
  startedAt: null,
  finishedAt: null,
  ...overrides
});

test('M6 客户端：来源能力分类响应解析与未授权处理', async () => {
  let requestCount = 0;
  const { client, calls } = makeClient((url, method) => {
    if (url.endsWith(`/recordings/${RECORDING_ID}/sources`) && requestCount++ === 0) {
      return new Response(JSON.stringify({
        recordingId: RECORDING_ID,
        downloadAvailable: true,
        downloadUnavailableReason: null,
        downloadUnavailableDetail: null,
        retryAfterSeconds: null,
        downloadSources: [{
          sourceId: SOURCE_ID, providerId: 'archiveorg', providerName: 'Internet Archive',
          capability: 'DOWNLOAD', title: '晴天', artists: ['周杰伦'], album: '叶惠美',
          fileName: 'song.flac', format: 'FLAC', mimeType: 'audio/flac', sizeBytes: 128,
          quality: 'FLAC 无损音频', license: 'CC BY 4.0',
          licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
          pageUrl: 'https://archive.org/details/item-1'
        }],
        capabilities: [
          { capability: 'DOWNLOAD', available: true, reason: null, detail: null, url: null },
          { capability: 'PREVIEW', available: false, reason: 'TERMS_UNVERIFIED', detail: '未核实', url: null },
          { capability: 'STORE_PAGE', available: false, reason: 'NO_STORE_PAGE', detail: null, url: null },
          { capability: 'LOCAL_FILE', available: true, reason: null, detail: '桌面端管理', url: null }
        ]
      }), { status: 200 });
    }
    return new Response(JSON.stringify({ code: 'UNAUTHENTICATED', message: '请先登录' }), { status: 401 });
  });

  const outcome = await client.getRecordingSources(RECORDING_ID);
  assert.equal(outcome.ok, true);
  assert.equal(outcome.sources.downloadAvailable, true);
  assert.equal(outcome.sources.downloadSources[0].capability, 'DOWNLOAD');
  assert.equal(outcome.sources.downloadSources[0].sourceId, SOURCE_ID);
  assert.equal(outcome.sources.downloadSources[0].license, 'CC BY 4.0');
  assert.equal(outcome.sources.capabilities.length, 4);
  assert.equal(outcome.sources.capabilities[1].reason, 'TERMS_UNVERIFIED');
  assert.equal(calls[0].method, 'GET');

  const unauthorized = await client.getRecordingSources(RECORDING_ID);
  assert.equal(unauthorized.ok, false);
  assert.equal(unauthorized.unauthorized, true);
});

test('M6 客户端：下载任务创建/列表/查询/取消/失败回报路径与解析', async () => {
  const { client, calls } = makeClient((url, method) => {
    if (url.endsWith(`/recordings/${RECORDING_ID}/downloads`) && method === 'POST') {
      return new Response(JSON.stringify(taskJson({ deduplicated: true })), { status: 200 });
    }
    if (url.includes('/api/v1/downloads?')) {
      return new Response(JSON.stringify({
        items: [taskJson({ status: 'RUNNING', bytesDownloaded: 64 })],
        page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (url.endsWith(`/downloads/${TASK_ID}/cancel`) && method === 'POST') {
      return new Response(JSON.stringify(taskJson({ status: 'CANCELLED' })), { status: 200 });
    }
    if (url.endsWith(`/downloads/${TASK_ID}/failure`) && method === 'POST') {
      return new Response(JSON.stringify(taskJson({ status: 'FAILED', errorCode: 'LOCAL_SAVE_FAILED' })), { status: 200 });
    }
    if (url.endsWith(`/downloads/${TASK_ID}`) && method === 'GET') {
      return new Response(JSON.stringify(taskJson({ status: 'COMPLETED', bytesDownloaded: 128 })), { status: 200 });
    }
    return new Response('{}', { status: 404 });
  });

  const created = await client.createDownloadTask(RECORDING_ID, SOURCE_ID);
  assert.equal(created.ok, true);
  assert.equal(created.task.taskId, TASK_ID);
  assert.equal(created.task.deduplicated, true);
  assert.equal(calls[0].method, 'POST');
  assert.deepEqual(calls[0].body, { sourceId: SOURCE_ID });

  const list = await client.listDownloadTasks(0, 20);
  assert.equal(list.ok, true);
  assert.equal(list.items[0].status, 'RUNNING');
  assert.equal(list.items[0].bytesDownloaded, 64);

  const got = await client.getDownloadTask(TASK_ID);
  assert.equal(got.task.status, 'COMPLETED');

  const cancelled = await client.cancelDownloadTask(TASK_ID);
  assert.equal(cancelled.task.status, 'CANCELLED');
  assert.equal(calls[3].method, 'POST');

  const reported = await client.reportDownloadFailure(TASK_ID, 'LOCAL_SAVE_FAILED', '校验失败');
  assert.equal(reported.task.status, 'FAILED');
  assert.equal(calls[4].body.errorCode, 'LOCAL_SAVE_FAILED');
});

function makeManager(options = {}) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-download-test-'));
  const userData = path.join(root, 'user-data');
  const defaultDir = path.join(root, 'music');
  fs.mkdirSync(userData, { recursive: true });
  const localStore = new LocalMusicStore(userData);
  const localMusic = new LocalMusicService(localStore, defaultDir, () => {});
  const calls = [];
  const events = [];
  let taskState = taskJson(options.taskOverrides);
  const client = {
    async createDownloadTask() { return { ok: true, task: { ...taskState }, error: null, unauthorized: false }; },
    async cancelDownloadTask(taskId) {
      calls.push({ method: 'cancel', taskId });
      taskState = { ...taskState, status: 'CANCELLED' };
      return { ok: true, task: { ...taskState }, error: null, unauthorized: false };
    },
    async reportDownloadFailure(taskId, errorCode, errorMessage) {
      calls.push({ method: 'failure', taskId, errorCode, errorMessage });
      return { ok: true, task: { ...taskState, status: 'FAILED', errorCode, errorMessage }, error: null, unauthorized: false };
    },
    async listDownloadTasks() { return { ok: true, items: [taskState], page: 0, size: 20, totalElements: 1, totalPages: 1, error: null, unauthorized: false }; },
    async getDownloadTask() { return { ok: true, task: taskState, error: null, unauthorized: false }; }
  };
  const auth = { token: 'token-1', getAccessToken() { return this.token; }, invalidated: false, invalidateSession() { this.invalidated = true; } };
  const store = { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 }) };
  const manager = new DownloadManager({
    store,
    auth,
    client,
    localMusic,
    localStore,
    log: () => {},
    onUpdate: (event) => events.push(event),
    fetchImpl: options.fetchImpl
  });
  return { manager, events, calls, localStore, localMusic, defaultDir, root, client };
}

function fakeAudio(size = 128) {
  const bytes = Buffer.alloc(size, 0);
  bytes.write('ID3', 0, 'latin1');
  return bytes;
}

function waitForEvent(events, predicate, timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const started = Date.now();
    const timer = setInterval(() => {
      const found = events.find(predicate);
      if (found) {
        clearInterval(timer);
        resolve(found);
      } else if (Date.now() - started > timeoutMs) {
        clearInterval(timer);
        reject(new Error(`等待事件超时，已收到 ${events.map((event) => event.phase).join(',')}`));
      }
    }, 10);
  });
}

test('M6 下载主进程：流式保存、进度事件、安全命名、完整性校验与本地关联', async () => {
  const audio = fakeAudio(128);
  const { manager, events, localStore, localMusic } = makeManager({
    fetchImpl: async (url, init) => {
      assert.match(url, /\/api\/v1\/downloads\/.+\/content$/);
      assert.equal(init.headers.Authorization, 'Bearer token-1');
      return new Response(audio, {
        status: 200,
        headers: { 'Content-Type': 'audio/mpeg', 'Content-Length': String(audio.length) }
      });
    }
  });

  const started = await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  assert.equal(started.ok, true);
  assert.equal(started.started, true);
  const saved = await waitForEvent(events, (event) => event.phase === 'SAVED');
  assert.equal(saved.task.status, 'COMPLETED');
  assert.equal(saved.task.bytesDownloaded, 128);
  assert.equal(saved.localFile.filePath, path.join(localMusic.getSettings().downloadDirectory, '周杰伦', '晴天.mp3'));
  assert.equal(fs.existsSync(saved.localFile.filePath), true);
  assert.equal(fs.readFileSync(saved.localFile.filePath).length, 128);
  assert.equal(saved.localFile.managed, true);
  assert.equal(saved.localFile.sourceProvider, 'archiveorg');
  assert.equal(localStore.listFiles(RECORDING_ID).length, 1);
  assert.equal(events.some((event) => event.phase === 'RUNNING' && event.task.bytesDownloaded > 0), true);

});

test('M6 下载主进程：进行中重复点击同一来源复用任务，不启动第二个并行任务', async () => {
  const { manager, events, defaultDir } = makeManager({
    fetchImpl: async (_url, init) => {
      const signal = init.signal;
      const body = new ReadableStream({
        start(controller) {
          controller.enqueue(new Uint8Array(fakeAudio(64)));
          signal.addEventListener('abort', () => {
            const error = new Error('aborted');
            error.name = 'AbortError';
            controller.error(error);
          });
        }
      });
      return new Response(body, { status: 200, headers: { 'Content-Type': 'audio/mpeg' } });
    }
  });
  const first = await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  assert.equal(first.ok, true);
  assert.equal(first.started, true);
  await waitForEvent(events, (event) => event.phase === 'RUNNING');
  const second = await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  assert.equal(second.ok, true);
  assert.equal(second.started, false);
  assert.equal(second.task.taskId, first.task.taskId);
  assert.equal(fs.existsSync(defaultDir) ? true : false, true);
  await manager.cancel(TASK_ID);
  await waitForEvent(events, (event) => event.phase === 'CANCELLED');
});

test('M6 下载主进程：失败状态、HTML 文件拒绝、清理临时文件并回报后端失败', async () => {
  const html = Buffer.from('<html>error</html>');
  const { manager, events, calls, localMusic } = makeManager({
    fetchImpl: async () => new Response(html, {
      status: 200,
      headers: { 'Content-Type': 'audio/mpeg', 'Content-Length': String(html.length) }
    })
  });
  const started = await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  assert.equal(started.ok, true);
  const failed = await waitForEvent(events, (event) => event.phase === 'FAILED');
  assert.match(failed.error, /HTML|校验失败/);
  assert.equal(calls.some((call) => call.method === 'failure' && (call.errorCode === 'LOCAL_FILE_INVALID' || call.errorCode === 'LOCAL_SAVE_FAILED')), true);
  const root = localMusic.getSettings().downloadDirectory;
  assert.equal(fs.existsSync(root) ? fs.readdirSync(root).some((name) => name.endsWith('.part')) : false, false);
  assert.equal(fs.existsSync(path.join(root, '周杰伦', '晴天.mp3')), false);
  assert.equal(fs.readdirSync(localMusic.getSettings().downloadDirectory).length, 0);
});

test('M6 下载主进程：取消执行中的任务会中止流、清理 .part 并发出 CANCELLED', async () => {
  const { manager, events, calls, localMusic } = makeManager({
    fetchImpl: async (_url, init) => {
      const signal = init.signal;
      const body = new ReadableStream({
        start(controller) {
          controller.enqueue(new Uint8Array(fakeAudio(64)));
          signal.addEventListener('abort', () => {
            const error = new Error('aborted');
            error.name = 'AbortError';
            controller.error(error);
          });
        }
      });
      return new Response(body, {
        status: 200,
        headers: { 'Content-Type': 'audio/mpeg', 'Content-Length': '128' }
      });
    }
  });
  const started = await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  assert.equal(started.ok, true);
  await waitForEvent(events, (event) => event.phase === 'RUNNING' && event.task.bytesDownloaded === 64);
  const cancelled = await manager.cancel(TASK_ID);
  assert.equal(cancelled.ok, true);
  assert.equal(cancelled.task.status, 'CANCELLED');
  const cancelEvent = await waitForEvent(events, (event) => event.phase === 'CANCELLED');
  assert.equal(cancelEvent.task.status, 'CANCELLED');
  assert.equal(calls.some((call) => call.method === 'cancel'), true);
  const root = localMusic.getSettings().downloadDirectory;
  assert.equal(fs.existsSync(root) ? fs.readdirSync(root).some((name) => name.endsWith('.part')) : false, false);
});

test('M6 下载主进程：不完整流不会保存为完成文件', async () => {
  const audio = fakeAudio(64);
  const { manager, events } = makeManager({
    fetchImpl: async () => new Response(audio, {
      status: 200,
      headers: { 'Content-Type': 'audio/mpeg', 'Content-Length': '128' }
    })
  });
  await manager.start(RECORDING_ID, SOURCE_ID, '晴天', ['周杰伦']);
  const failed = await waitForEvent(events, (event) => event.phase === 'FAILED');
  assert.match(failed.error, /不完整|大小|预期/);
  assert.equal(events.some((event) => event.phase === 'SAVED'), false);
});
