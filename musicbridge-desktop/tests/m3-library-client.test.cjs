const test = require('node:test');
const assert = require('node:assert/strict');
const { RecognitionClient } = require('../dist-electron/recognitions.js');

function makeClient() {
  const calls = [];
  const store = {
    get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 })
  };
  const auth = {
    getAccessToken: () => 'token-1',
    invalidated: false,
    invalidateSession() {
      this.invalidated = true;
    }
  };
  const client = new RecognitionClient(store, auth, () => {});
  global.fetch = async (url, options) => {
    calls.push({ url, method: options.method, body: options.body ? JSON.parse(options.body) : null });
    const path = new URL(url).pathname;
    const method = options.method;
    if (path.startsWith('/api/v1/library/recordings/') && path.endsWith('/favorite')) {
      return new Response(JSON.stringify({
        recordingId: '11111111-1111-4111-8111-111111111111',
        favorite: method === 'PUT'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (path === '/api/v1/library/recordings/11111111-1111-4111-8111-111111111111' && method === 'DELETE') {
      return new Response(null, { status: 204 });
    }
    if (path === '/api/v1/library/recordings/import' && method === 'POST') {
      return new Response(JSON.stringify({
        addedAt: '2026-12-26T08:00:00Z', favorite: false, source: 'LOCAL_IMPORT',
        recording: { recordingId: '44444444-4444-4444-8444-444444444444', title: '夜曲',
          artists: ['周杰伦'], durationMs: 225000, versionType: 'ORIGINAL', externalIds: {} },
        work: { workId: 'work-import', title: '夜曲', language: null, localPlaceholder: true },
        releaseTrack: { releaseTrackId: 'track-import', discNumber: 1, trackNumber: 1, position: 0, durationMs: 225000 },
        release: { releaseId: 'release-import', title: '十一月的萧邦', releaseDate: null,
          country: null, status: null, mediumFormat: null, isLocalPlaceholder: true }
      }), { status: 201, headers: { 'Content-Type': 'application/json' } });
    }
    if (path === '/api/v1/library/favorites') {
      return new Response(JSON.stringify({
        items: [{
          addedAt: '2026-12-23T12:00:00Z', favorite: true, source: 'RECOGNITION',
          recording: { recordingId: '11111111-1111-4111-8111-111111111111', title: '晴天',
            artists: ['周杰伦'], durationMs: 269000, versionType: 'ORIGINAL', externalIds: {} },
          work: { workId: 'work-1', title: '晴天', language: null, localPlaceholder: true },
          releaseTrack: null, release: null
        }],
        page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (path === '/api/v1/recognition-history') {
      return new Response(JSON.stringify({
        items: [{ id: 'h1', recognitionId: 'r1', status: 'NO_MATCH', title: null, artists: [],
          album: null, recordingId: null, providerId: 'audd', errorCode: null,
          recognizedAt: '2026-12-23T12:00:00Z' }],
        page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (path === '/api/v1/playlists' && method === 'GET') {
      return new Response(JSON.stringify({ items: [{ playlistId: '22222222-2222-4222-8222-222222222222', title: '通勤', itemCount: 0,
        createdAt: '2026-12-23T12:00:00Z', updatedAt: '2026-12-23T12:00:00Z' }] }), { status: 200 });
    }
    if (path === '/api/v1/playlists' && method === 'POST') {
      return new Response(JSON.stringify({ playlistId: '33333333-3333-4333-8333-333333333333', title: '新歌单', itemCount: 0,
        createdAt: '2026-12-23T12:00:00Z', updatedAt: '2026-12-23T12:00:00Z' }), { status: 201 });
    }
    if (path === '/api/v1/playlists/22222222-2222-4222-8222-222222222222' && method === 'PATCH') {
      return new Response(JSON.stringify({ playlistId: '22222222-2222-4222-8222-222222222222', title: '改名', itemCount: 0,
        createdAt: '2026-12-23T12:00:00Z', updatedAt: '2026-12-23T12:01:00Z' }), { status: 200 });
    }
    if (path === '/api/v1/playlists/22222222-2222-4222-8222-222222222222' && method === 'DELETE') {
      return new Response(null, { status: 204 });
    }
    if (path === '/api/v1/playlists/22222222-2222-4222-8222-222222222222/items' && method === 'GET') {
      return new Response(JSON.stringify({
        playlistId: '22222222-2222-4222-8222-222222222222', title: '通勤', items: [{
          playlistItemId: 'pi1', addedAt: '2026-12-23T12:02:00Z', sortKey: '001',
          favorite: false, source: 'RECOGNITION',
          recording: { recordingId: '11111111-1111-4111-8111-111111111111', title: '晴天',
            artists: ['周杰伦'], durationMs: 269000, versionType: 'ORIGINAL', externalIds: {} },
          work: { workId: 'work-1', title: '晴天', language: null, localPlaceholder: true },
          releaseTrack: null, release: null
        }], page: 0, size: 100, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (path === '/api/v1/playlists/22222222-2222-4222-8222-222222222222/items' && method === 'POST') {
      return new Response(JSON.stringify({ playlistItemId: 'pi1',
        recordingId: '11111111-1111-4111-8111-111111111111', added: true }), { status: 200 });
    }
    if (path.startsWith('/api/v1/playlists/22222222-2222-4222-8222-222222222222/items/') && method === 'DELETE') {
      return new Response(null, { status: 204 });
    }
    if (path === '/api/v1/settings' && method === 'GET') {
      return new Response(JSON.stringify({
        lyrics: { language: 'zh-CN', preferSynced: true },
        providers: [{ providerId: 'audd', capability: 'RECOGNITION', enabled: false, priority: 100,
          configReady: false, missingConfigItems: ['api-key'], runtimeDisabled: false,
          runtimeDisableReason: null }]
      }), { status: 200 });
    }
    if (path === '/api/v1/settings' && method === 'PUT') {
      const body = JSON.parse(options.body);
      return new Response(JSON.stringify({
        lyrics: body.lyrics,
        providers: body.providers.map((item) => ({ ...item, capability: 'RECOGNITION',
          configReady: true, missingConfigItems: [], runtimeDisabled: false, runtimeDisableReason: null }))
      }), { status: 200 });
    }
    return new Response(JSON.stringify({ code: 'NOT_FOUND', message: 'not found' }), { status: 404 });
  };
  return { client, calls, auth };
}

test('M3 收藏：PUT/DELETE 路径、解析与 401 处理', async () => {
  const { client, calls } = makeClient();
  const add = await client.setFavorite('11111111-1111-4111-8111-111111111111', true);
  assert.equal(add.ok, true);
  assert.equal(add.favorite, true);
  const remove = await client.setFavorite('11111111-1111-4111-8111-111111111111', false);
  assert.equal(remove.favorite, false);
  assert.equal(calls[0].method, 'PUT');
  assert.equal(calls[0].url, 'http://127.0.0.1:18080/api/v1/library/recordings/11111111-1111-4111-8111-111111111111/favorite');
  assert.equal(calls[1].method, 'DELETE');
});

test('曲库删除：DELETE 路径、UUID 校验与 404 处理', async () => {
  const { client, calls } = makeClient();
  const invalid = await client.removeFromLibrary('not-a-uuid');
  assert.equal(invalid.ok, false);
  assert.equal(calls.length, 0);

  const removed = await client.removeFromLibrary('11111111-1111-4111-8111-111111111111');
  assert.equal(removed.ok, true);
  assert.equal(removed.error, null);
  assert.equal(calls[0].method, 'DELETE');
  assert.equal(calls[0].url,
    'http://127.0.0.1:18080/api/v1/library/recordings/11111111-1111-4111-8111-111111111111');

  const missing = await client.removeFromLibrary('99999999-9999-4999-8999-999999999999');
  assert.equal(missing.ok, false);
  assert.equal(missing.statusCode, 404);
  assert.ok(missing.error);
});

test('M3 收藏列表与识别历史解析', async () => {
  const { client, calls } = makeClient();
  const favorites = await client.listFavorites(0, 20);
  assert.equal(favorites.ok, true);
  assert.equal(favorites.page.items[0].favorite, true);
  assert.equal(calls[0].url, 'http://127.0.0.1:18080/api/v1/library/favorites?page=0&size=20');
  const history = await client.listRecognitionHistory(0, 20, 'NO_MATCH');
  assert.equal(history.ok, true);
  assert.equal(history.page.items[0].status, 'NO_MATCH');
  assert.equal(history.page.items[0].title, null);
  assert.match(calls[1].url, /status=NO_MATCH/);
});

test('M3 歌单 CRUD 与歌曲增删查客户端', async () => {
  const { client, calls } = makeClient();
  const list = await client.listPlaylists();
  assert.equal(list.ok, true);
  assert.equal(list.items[0].title, '通勤');
  const created = await client.createPlaylist('新歌单');
  assert.equal(created.playlist.title, '新歌单');
  const renamed = await client.renamePlaylist('22222222-2222-4222-8222-222222222222', '改名');
  assert.equal(renamed.playlist.title, '改名');
  const deleted = await client.deletePlaylist('22222222-2222-4222-8222-222222222222');
  assert.equal(deleted.ok, true);
  const items = await client.listPlaylistItems('22222222-2222-4222-8222-222222222222', 0, 100);
  assert.equal(items.page.items[0].recording.title, '晴天');
  const added = await client.addPlaylistItem('22222222-2222-4222-8222-222222222222', '11111111-1111-4111-8111-111111111111');
  assert.equal(added.added, true);
  const removed = await client.removePlaylistItem('22222222-2222-4222-8222-222222222222', '11111111-1111-4111-8111-111111111111');
  assert.equal(removed.ok, true);
  assert.equal(calls.find((call) => call.method === 'PATCH').body.title, '改名');
});

test('M3 设置：读取 Provider 不含密钥字段，保存请求只含 lyrics/providers 非密钥配置', async () => {
  const { client, calls } = makeClient();
  const got = await client.getSettings();
  assert.equal(got.ok, true);
  assert.equal(got.settings.lyrics.language, 'zh-CN');
  assert.equal('apiKey' in got.settings.providers[0], false);
  const saved = await client.updateSettings(
    { language: 'zh-TW', preferSynced: false },
    [{ providerId: 'audd', enabled: true, priority: 90 }]
  );
  assert.equal(saved.ok, true);
  const put = calls.find((call) => call.method === 'PUT');
  assert.deepEqual(put.body.providers, [{ providerId: 'audd', enabled: true, priority: 90 }]);
  assert.equal(JSON.stringify(put.body).includes('apiKey'), false);
});

test('M3 设置：解析后端 acrCloud 视图并透传 ACRCloud 配置更新', async () => {
  const { client } = makeClient();
  let putBody = null;
  global.fetch = async (url, options) => {
    const path = new URL(url).pathname;
    if (path === '/api/v1/settings' && options.method === 'GET') {
      return new Response(JSON.stringify({
        lyrics: { language: 'zh-CN', preferSynced: true },
        providers: [{ providerId: 'acrcloud', capability: 'RECOGNITION', enabled: true, priority: 110,
          configReady: true, missingConfigItems: [], runtimeDisabled: false, runtimeDisableReason: null }],
        acrCloud: { enabled: true, configReady: true, accessKeyConfigured: true,
          accessSecretConfigured: true, host: 'identify-cn-north-1.acrcloud.cn', missingConfigItems: [] }
      }), { status: 200 });
    }
    if (path === '/api/v1/settings' && options.method === 'PUT') {
      putBody = JSON.parse(options.body);
      return new Response(JSON.stringify({
        lyrics: putBody.lyrics,
        providers: putBody.providers,
        acrCloud: {
          enabled: true, configReady: true, accessKeyConfigured: true,
          accessSecretConfigured: true, host: putBody.recognition.acrCloud.host, missingConfigItems: []
        }
      }), { status: 200 });
    }
    return new Response(JSON.stringify({ code: 'NOT_FOUND' }), { status: 404 });
  };
  const got = await client.getSettings();
  assert.equal(got.ok, true);
  assert.deepEqual(got.settings.acrCloud, {
    enabled: true, configReady: true, accessKeyConfigured: true,
    accessSecretConfigured: true, host: 'identify-cn-north-1.acrcloud.cn', missingConfigItems: []
  });
  const saved = await client.updateSettings(
    { language: 'zh-CN', preferSynced: true },
    [{ providerId: 'acrcloud', enabled: true, priority: 110 }],
    undefined,
    undefined,
    { acrCloud: { accessKey: 'fake-key', accessSecret: 'fake-secret', host: 'identify-cn-north-1.acrcloud.cn' } }
  );
  assert.equal(saved.ok, true);
  assert.deepEqual(putBody.recognition.acrCloud, {
    accessKey: 'fake-key', accessSecret: 'fake-secret', host: 'identify-cn-north-1.acrcloud.cn'
  });
  assert.equal(saved.settings.acrCloud.accessKeyConfigured, true);
  assert.equal(saved.settings.acrCloud.configReady, true);
});

test('M3 401 使本地会话失效', async () => {
  const { client, auth } = makeClient();
  global.fetch = async () => new Response(JSON.stringify({ code: 'UNAUTHENTICATED' }), { status: 401 });
  const outcome = await client.listPlaylists();
  assert.equal(outcome.ok, false);
  assert.equal(outcome.unauthorized, true);
  assert.equal(auth.invalidated, true);
});

test('M6 本地音乐导入：只提交元数据并解析返回曲库条目', async () => {
  const { client, calls } = makeClient();
  const outcome = await client.importLocalRecording({
    title: ' 夜曲 ', artists: ['周杰伦'], album: '十一月的萧邦', durationMs: 225000
  });
  assert.equal(outcome.ok, true);
  assert.equal(outcome.item.recording.recordingId, '44444444-4444-4444-8444-444444444444');
  assert.equal(outcome.item.source, 'LOCAL_IMPORT');
  assert.equal(outcome.item.release.title, '十一月的萧邦');
  const call = calls.find((item) => item.method === 'POST');
  assert.equal(call.url, 'http://127.0.0.1:18080/api/v1/library/recordings/import');
  assert.deepEqual(call.body, {
    title: '夜曲', artists: ['周杰伦'], album: '十一月的萧邦', durationMs: 225000
  });
  assert.equal(JSON.stringify(call.body).includes('filePath'), false);
  assert.equal(JSON.stringify(call.body).includes('userId'), false);

  const invalid = await client.importLocalRecording({ title: '  ', artists: [], album: null, durationMs: null });
  assert.equal(invalid.ok, false);
  assert.equal(invalid.error.kind, 'VALIDATION_FAILED');
});
