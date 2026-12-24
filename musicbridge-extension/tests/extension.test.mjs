import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  DEFAULT_CONFIG,
  loadConfig,
  saveConfig,
  normalizeConfig,
  validateConfigForSave,
  fetchStatus,
  submitContext,
  fetchContexts,
  updateFavorite
} from '../dist/src/api.js';
import {
  buildContextPayload,
  newClientContextId,
  isSupportedWebUrl,
  normalizePlaybackPosition,
  formatPlaybackPosition
} from '../dist/src/collector.js';
import { createMessageHandler } from '../dist/src/background-core.js';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');

function memoryStorage(initial = {}) {
  const data = { ...initial };
  return {
    data,
    async get(keys) {
      const result = {};
      for (const key of keys) {
        if (key in data) result[key] = data[key];
      }
      return result;
    },
    async set(items) {
      Object.assign(data, items);
    }
  };
}

const CONTEXT = {
  id: '11111111-1111-4111-8111-111111111111',
  pageTitle: '示例视频',
  pageUrl: 'https://example.com/watch?v=1',
  pageOrigin: 'https://example.com',
  videoTitle: '视频标题',
  playbackPositionMs: 4200,
  capturedAt: '2026-12-24T11:00:00.000Z',
  recordingId: null,
  recordingTitle: null,
  favorite: false,
  createdAt: '2026-12-24T11:00:01.000Z',
  updatedAt: '2026-12-24T11:00:01.000Z'
};

test('扩展权限最小化：只申请 activeTab/scripting/storage 与本机后端访问', () => {
  for (const target of ['chrome', 'firefox']) {
    const manifest = JSON.parse(readFileSync(join(root, 'dist', target, 'manifest.json'), 'utf-8'));
    assert.equal(manifest.manifest_version, 3);
    assert.deepEqual([...manifest.permissions].sort(), ['activeTab', 'scripting', 'storage']);
    assert.deepEqual(manifest.host_permissions, ['http://127.0.0.1/*', 'http://localhost/*']);
    assert.equal(JSON.stringify(manifest).includes('<all_urls>'), false);
    assert.equal(JSON.stringify(manifest).includes('*://*/*'), false);
    assert.equal('webRequest' in manifest, false);
    assert.equal('cookies' in manifest, false);
    assert.equal('history' in manifest, false);
    if (target === 'chrome') {
      assert.equal(manifest.background.service_worker, 'background.js');
    } else {
      assert.deepEqual(manifest.background.scripts, ['background.js']);
    }
    const popup = readFileSync(join(root, 'dist', target, 'popup.html'), 'utf-8');
    assert.equal(/<script[^>]+src=["']https?:/.test(popup), false, 'popup 不引用远程脚本');
    assert.match(popup, /<script src="popup\.js"><\/script>/);
  }
});

test('页面采集：标题/URL/视频位置读取与不支持页面降级', () => {
  const payload = buildContextPayload(
    { title: ' 视频页面 ', url: 'https://www.example.com/watch?v=1#t=5' },
    { videoAvailable: true, videoTitle: ' 视频标题 ', playbackPositionMs: 12345 },
    '2026-12-24T11:00:00.000Z',
    'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
  );
  assert.equal(payload.pageTitle, '视频页面');
  assert.equal(payload.pageUrl, 'https://www.example.com/watch?v=1#t=5');
  assert.equal(payload.videoTitle, '视频标题');
  assert.equal(payload.playbackPositionMs, 12345);
  assert.equal(payload.capturedAt, '2026-12-24T11:00:00.000Z');

  const noVideo = buildContextPayload(
    { title: '无视频页面', url: 'https://example.com/article' },
    { videoAvailable: false, videoTitle: 'ignored', playbackPositionMs: 999 }
  );
  assert.equal(noVideo.videoTitle, null);
  assert.equal(noVideo.playbackPositionMs, null);

  const videoWithoutTitle = buildContextPayload(
    { title: '页面', url: 'https://example.com/v' },
    { videoAvailable: true, videoTitle: null, playbackPositionMs: null }
  );
  assert.equal(videoWithoutTitle.videoTitle, null);
  assert.equal(videoWithoutTitle.playbackPositionMs, null);

  assert.throws(() => buildContextPayload(
    { title: '内部页面', url: 'chrome://extensions' },
    { videoAvailable: false, videoTitle: null, playbackPositionMs: null }
  ), /http\/https/);
  assert.throws(() => buildContextPayload(
    { title: '', url: 'https://example.com' },
    { videoAvailable: false, videoTitle: null, playbackPositionMs: null }
  ), /标题/);
  assert.equal(isSupportedWebUrl('javascript:alert(1)'), false);
  assert.equal(isSupportedWebUrl('https://user:pass@example.com'), false);
  assert.equal(normalizePlaybackPosition(-1), null);
  assert.equal(normalizePlaybackPosition(1234.6), 1235);
  assert.match(formatPlaybackPosition(null), /不可用/);
  assert.match(formatPlaybackPosition(65000), /1:05/);
  const id = newClientContextId();
  assert.match(id, /^[0-9a-f-]{36}$/);
});

test('API 客户端：令牌头、负载、状态与失败反馈明确', async () => {
  const calls = [];
  const fetchImpl = async (url, init) => {
    calls.push({ url, init });
    return new Response(JSON.stringify({ connected: true, userId: 'local-user', serverTime: 'x', contextCount: 2 }),
      { status: 200 });
  };
  const status = await fetchStatus({ apiBaseUrl: 'http://127.0.0.1:18080', token: 'pair-1' }, fetchImpl);
  assert.equal(status.ok, true);
  assert.equal(status.data.contextCount, 2);
  assert.equal(calls[0].url, 'http://127.0.0.1:18080/api/v1/extension/status');
  assert.equal(calls[0].init.headers['X-MusicBridge-Extension-Token'], 'pair-1');

  const missingToken = await fetchStatus(DEFAULT_CONFIG, fetchImpl);
  assert.equal(missingToken.ok, false);
  assert.equal(missingToken.error.code, 'PAIRING_REQUIRED');

  const payload = {
    clientContextId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    pageTitle: '标题', pageUrl: 'https://example.com', videoTitle: null,
    playbackPositionMs: null, capturedAt: '2026-12-24T11:00:00.000Z'
  };
  const sendCalls = [];
  const sendFetch = async (url, init) => {
    sendCalls.push(JSON.parse(init.body));
    return new Response(JSON.stringify({ context: CONTEXT, deduplicated: sendCalls.length > 1 }), { status: 201 });
  };
  const config = { apiBaseUrl: 'http://127.0.0.1:18080', token: 'pair-1' };
  const first = await submitContext(config, sendFetch, payload);
  assert.equal(first.ok, true);
  assert.equal(first.data.deduplicated, false);
  const second = await submitContext(config, sendFetch, payload);
  assert.equal(second.ok, true);
  assert.deepEqual(sendCalls[0].clientContextId, sendCalls[1].clientContextId);
  assert.deepEqual(sendCalls[0], payload);

  const authError = await fetchStatus(config, async () =>
    new Response(JSON.stringify({ code: 'EXTENSION_UNAUTHORIZED', message: 'bad token' }), { status: 401 }));
  assert.equal(authError.ok, false);
  assert.equal(authError.statusCode, 401);
  assert.match(authError.error.message, /配对令牌/);

  const refused = await fetchStatus(config, async () => {
    const error = new TypeError('fetch failed');
    error.cause = { code: 'ECONNREFUSED' };
    throw error;
  });
  assert.equal(refused.ok, false);
  assert.equal(refused.error.code, 'CONNECTION_FAILED');
  assert.match(refused.error.message, /连接被拒绝/);

  const timeout = await fetchStatus(config, async () => {
    const error = new Error('aborted');
    error.name = 'AbortError';
    throw error;
  });
  assert.equal(timeout.error.code, 'TIMEOUT');
});

test('配置保存校验：只允许本机后端与合法令牌', async () => {
  assert.match(validateConfigForSave({ apiBaseUrl: 'https://evil.example', token: 'x' }), /本机后端/);
  assert.match(validateConfigForSave({ apiBaseUrl: 'ftp://127.0.0.1', token: 'x' }), /http/);
  assert.match(validateConfigForSave({ apiBaseUrl: 'http://127.0.0.1:18080', token: '' }), /令牌/);
  assert.equal(validateConfigForSave({ apiBaseUrl: 'http://127.0.0.1:18080', token: 'pair' }), null);
  assert.deepEqual(normalizeConfig(null), DEFAULT_CONFIG);
  const storage = memoryStorage();
  await saveConfig(storage, { apiBaseUrl: 'http://127.0.0.1:18099/', token: ' abc ' });
  const loaded = await loadConfig(storage);
  assert.equal(loaded.apiBaseUrl, 'http://127.0.0.1:18099');
  assert.equal(loaded.token, 'abc');
});

test('Service Worker 消息：每次请求重读 storage，休眠恢复与重复发送幂等', async () => {
  const storage = memoryStorage({
    musicbridge_config: { apiBaseUrl: 'http://127.0.0.1:18080', token: 'pair-1' }
  });
  const requests = [];
  const fetchImpl = async (url, init) => {
    requests.push({ url, method: init.method, body: init.body ? JSON.parse(init.body) : null });
    if (url.endsWith('/status')) {
      return new Response(JSON.stringify({ connected: true, userId: 'local-user', contextCount: 1 }), { status: 200 });
    }
    if (url.endsWith('/contexts') && init.method === 'POST') {
      const body = JSON.parse(init.body);
      return new Response(JSON.stringify({
        context: { ...CONTEXT, pageTitle: body.pageTitle },
        deduplicated: requests.filter((item) => item.url.endsWith('/contexts')).length > 1
      }), { status: requests.filter((item) => item.url.endsWith('/contexts')).length > 1 ? 200 : 201 });
    }
    if (url.endsWith('/contexts?page=0&size=20')) {
      return new Response(JSON.stringify({
        items: [{ ...CONTEXT, recordingId: '22222222-2222-4222-8222-222222222222',
          recordingTitle: '晴天', favorite: false }],
        page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (url.includes('/favorite')) {
      return new Response(JSON.stringify({ ...CONTEXT, favorite: init.method === 'PUT' }), { status: 200 });
    }
    return new Response('{}', { status: 404 });
  };
  const handler = createMessageHandler({ storage, fetchImpl });

  const settings = await handler({ type: 'GET_SETTINGS' });
  assert.equal(settings.config.token, 'pair-1');
  const status = await handler({ type: 'GET_STATUS' });
  assert.equal(status.ok, true);
  assert.equal(status.data.userId, 'local-user');

  // 模拟 Service Worker 重启：新建 handler 实例，仅共享 storage
  storage.data.musicbridge_config = { apiBaseUrl: 'http://127.0.0.1:18081', token: 'pair-2' };
  const restarted = createMessageHandler({ storage, fetchImpl });
  const statusAfterRestart = await restarted({ type: 'GET_STATUS' });
  assert.equal(statusAfterRestart.ok, true);
  assert.ok(requests.at(-1).url.startsWith('http://127.0.0.1:18081'));

  const payload = {
    clientContextId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    pageTitle: '重复发送页面', pageUrl: 'https://example.com/watch', videoTitle: null,
    playbackPositionMs: null, capturedAt: '2026-12-24T11:00:00.000Z'
  };
  const first = await restarted({ type: 'SEND_CONTEXT', payload });
  assert.equal(first.ok, true);
  assert.equal(first.data.deduplicated, false);
  const second = await restarted({ type: 'SEND_CONTEXT', payload });
  assert.equal(second.ok, true);
  assert.equal(second.data.deduplicated, true);
  assert.equal(requests.filter((item) => item.method === 'POST').length, 2);

  const badPayload = await restarted({ type: 'SEND_CONTEXT', payload: { clientContextId: 1 } });
  assert.equal(badPayload.ok, false);
  assert.equal(badPayload.code, 'VALIDATION_FAILED');

  const list = await restarted({ type: 'LIST_CONTEXTS' });
  assert.equal(list.ok, true);
  assert.equal(list.data.items[0].recordingTitle, '晴天');
  const favorite = await restarted({
    type: 'SET_FAVORITE',
    contextId: '11111111-1111-4111-8111-111111111111',
    favorite: true
  });
  assert.equal(favorite.ok, true);
  assert.equal(favorite.data.favorite, true);

  const badSave = await restarted({
    type: 'SAVE_SETTINGS', config: { apiBaseUrl: 'https://evil.example', token: 'x' }
  });
  assert.equal(badSave.ok, false);
  assert.equal(badSave.code, 'VALIDATION_FAILED');
  const goodSave = await restarted({
    type: 'SAVE_SETTINGS', config: { apiBaseUrl: 'http://localhost:18080', token: 'new-token' }
  });
  assert.equal(goodSave.ok, true);
  assert.equal(goodSave.config.token, 'new-token');
  const unsupported = await restarted({ type: 'EVAL_SCRIPT' });
  assert.equal(unsupported.ok, false);
  assert.equal(unsupported.code, 'UNSUPPORTED_MESSAGE');
});
