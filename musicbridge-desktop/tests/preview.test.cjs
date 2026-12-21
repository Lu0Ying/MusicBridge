const test = require('node:test');
const assert = require('node:assert/strict');
const descriptor = require('../dist-electron/preview-descriptor.js');

const CANDIDATE = {
  title: '晴天',
  artists: ['周杰倫'],
  album: null,
  durationMs: 269000
};

const ENRICH_MATCHED = {
  matchStatus: 'MATCHED',
  confidence: 0.86,
  metadata: {
    title: '晴天',
    artists: ['周杰倫'],
    album: '葉惠美',
    releaseDate: '2003-07-31',
    durationMs: 269746,
    isrc: 'TWK970300101',
    recordingMbid: '11111111-1111-4111-8111-111111111111',
    releaseMbid: '22222222-2222-4222-8222-222222222222'
  },
  cover: { available: true, size: 500, source: 'CAA', reason: null },
  provenance: { title: 'MUSICBRAINZ', album: 'MUSICBRAINZ' },
  conflicts: [],
  generatedAt: '2026-12-21T10:00:00.000Z'
};

const PREVIEW_AVAILABLE = {
  available: true,
  source: 'ITUNES',
  region: 'TW',
  durationSeconds: 30,
  mimeType: 'audio/mp4',
  expiresAt: '2026-12-21T10:15:00.000Z',
  downloadAllowed: false,
  streamUrl: '/api/v1/recognitions/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/candidates/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/preview/stream',
  reason: null,
  retryAfterSeconds: null
};

const PREVIEW_TERMS_UNVERIFIED = {
  available: false,
  source: null,
  region: null,
  durationSeconds: null,
  mimeType: null,
  expiresAt: null,
  downloadAllowed: false,
  streamUrl: null,
  reason: 'TERMS_UNVERIFIED',
  retryAfterSeconds: null
};

test('1. 识别成功：先把候选自身的基础信息展示出来', () => {
  const track = descriptor.buildTrackDisplay(CANDIDATE, null, 'IDLE');
  assert.equal(track.title, '晴天');
  assert.deepEqual(track.artists, ['周杰倫']);
  assert.equal(track.matchTone, 'unmatched');
  assert.equal(track.releaseYear, null);
});

test('2. 补全成功：专辑与发行年来自上游资料', () => {
  const enrich = descriptor.parseEnrichBody(ENRICH_MATCHED);
  const track = descriptor.buildTrackDisplay(CANDIDATE, enrich, 'READY');
  assert.equal(track.album, '葉惠美');
  assert.equal(track.releaseYear, '2003');
  assert.equal(track.matchTone, 'ok');
  assert.equal(track.verified, true);
  assert.equal(enrich.verified, true);
});

test('3. 补全失败：保留基础识别结果，不退回空白', () => {
  const track = descriptor.buildTrackDisplay(CANDIDATE, null, 'FAILED');
  assert.equal(track.title, '晴天');
  assert.deepEqual(track.artists, ['周杰倫']);
  assert.match(track.matchLabel, /补全失败/);
  assert.equal(track.releaseYear, null);
  assert.equal(track.matchTone, 'warn');
});

test('4. 补全中：明确区分「正在补全」而不是已匹配', () => {
  const track = descriptor.buildTrackDisplay(CANDIDATE, null, 'LOADING');
  assert.match(track.matchLabel, /正在补全/);
  assert.notEqual(track.matchTone, 'ok');
});

test('5. 未匹配：即使返回了发行日期也不当作已核实信息展示', () => {
  const enrich = descriptor.parseEnrichBody({
    ...ENRICH_MATCHED,
    matchStatus: 'UNMATCHED',
    metadata: { ...ENRICH_MATCHED.metadata, album: null }
  });
  const track = descriptor.buildTrackDisplay(CANDIDATE, enrich, 'READY');
  assert.equal(track.releaseYear, null);
  assert.match(track.matchLabel, /未核实/);
  assert.equal(enrich.verified, false);
});

test('6. 封面正常：可获取时给出可用标记与来源', () => {
  const enrich = descriptor.parseEnrichBody(ENRICH_MATCHED);
  assert.equal(enrich.cover.available, true);
  assert.equal(enrich.cover.source, 'CAA');
  assert.equal(descriptor.coverPlaceholderNeeded('data:image/jpeg;base64,AAA'), false);
});

test('7. 封面缺失：使用占位图，不出现破图', () => {
  const enrich = descriptor.parseEnrichBody({
    ...ENRICH_MATCHED,
    cover: { available: false, size: null, source: null, reason: 'COVER_NOT_FOUND' }
  });
  assert.equal(enrich.cover.available, false);
  assert.equal(descriptor.coverPlaceholderNeeded(null), true);
  assert.equal(descriptor.coverPlaceholderNeeded(''), true);
});

test('8. 试听可用：来源、时长与「不可下载」硬约束都要成立', () => {
  const parsed = descriptor.parsePreviewBody(PREVIEW_AVAILABLE);
  assert.equal(parsed.view.available, true);
  assert.equal(parsed.view.source, 'ITUNES');
  assert.equal(parsed.view.durationSeconds, 30);
  assert.equal(parsed.view.downloadAllowed, false);
  assert.equal(parsed.streamPath.startsWith('/api/v1/'), true);
});

test('9. 试听不可用：terms 未核实给出对应的阻塞文案', () => {
  const parsed = descriptor.parsePreviewBody(PREVIEW_TERMS_UNVERIFIED);
  assert.equal(parsed.view.available, false);
  assert.equal(parsed.streamPath, null);
  assert.match(descriptor.previewReasonText(parsed.view.reason), /条款尚未核实/);
  assert.equal(descriptor.isRetryablePreviewReason(parsed.view.reason), false);
});

test('10. 五种试听 reason 都有独立的中文文案', () => {
  const reasons = [
    'NO_PREVIEW_FOUND',
    'REGION_NOT_SUPPORTED',
    'PROVIDER_UNREACHABLE',
    'UPSTREAM_LIMITED',
    'TERMS_UNVERIFIED'
  ];
  const texts = reasons.map((reason) => descriptor.previewReasonText(reason));
  assert.equal(new Set(texts).size, reasons.length);
  for (const text of texts) {
    assert.equal(typeof text, 'string');
    assert.equal(text.length > 0, true);
  }
});

test('11. 上游限流：文案带等待秒数，并标记为可重试', () => {
  const text = descriptor.previewReasonText('UPSTREAM_LIMITED', 12);
  assert.match(text, /12 秒/);
  assert.equal(descriptor.isRetryablePreviewReason('UPSTREAM_LIMITED'), true);
  assert.equal(descriptor.isRetryablePreviewReason('NO_PREVIEW_FOUND'), false);
});

test('12. 未知 reason 回退通用文案，不透出后端 detail 原文', () => {
  const text = descriptor.previewReasonText('SOMETHING_NEW');
  assert.equal(text, '试听暂不可用，请稍后重试');
  assert.equal(descriptor.previewReasonText(null), '试听暂不可用，请稍后重试');
});

test('13. 播放地址：渲染进程只拿到 app:// 地址，不含第三方域名与凭据', () => {
  const candidateId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const url = descriptor.buildPreviewStreamUrl(candidateId, 1);
  assert.equal(url.startsWith('app://musicbridge-preview/'), true);
  assert.equal(url.includes('http'), false);
  assert.equal(/token|bearer|authorization/i.test(url), false);
  assert.equal(url.includes('itunes'), false);
  assert.equal(descriptor.parsePreviewStreamUrl(url), candidateId);
});

test('14. 播放地址：非法候选 ID 与非法地址一律拒绝', () => {
  assert.throws(() => descriptor.buildPreviewStreamUrl('not-a-uuid', 1), /UUID/);
  assert.equal(descriptor.parsePreviewStreamUrl('app://musicbridge-preview/not-a-uuid'), null);
  assert.equal(descriptor.parsePreviewStreamUrl('https://itunes.apple.com/x.m4a'), null);
  assert.equal(descriptor.parsePreviewStreamUrl('app://other-host/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'), null);
});

test('15. 后端若下发绝对地址：直接丢弃，不产生第三方请求', () => {
  const parsed = descriptor.parsePreviewBody({
    ...PREVIEW_AVAILABLE,
    streamUrl: 'https://itunes.apple.com/preview.m4a'
  });
  assert.equal(parsed.view.available, true);
  assert.equal(parsed.streamPath, null);
});

test('16. 试听过期后重新获取：同一候选换 nonce 得到新的播放地址', () => {
  const candidateId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const first = descriptor.buildPreviewStreamUrl(candidateId, 1);
  const second = descriptor.buildPreviewStreamUrl(candidateId, 2);
  assert.notEqual(first, second);
  assert.equal(descriptor.parsePreviewStreamUrl(first), candidateId);
  assert.equal(descriptor.parsePreviewStreamUrl(second), candidateId);
});

test('17. 描述符过期：访问即失效并从缓存移除', () => {
  const store = new descriptor.PreviewDescriptorStore();
  const candidateId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const parsed = descriptor.parsePreviewBody(PREVIEW_AVAILABLE);
  store.put({
    candidateId,
    recognitionId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    view: parsed.view,
    streamPath: parsed.streamPath,
    expiresAtMs: Date.now() - 1000
  });
  assert.equal(store.get(candidateId), null);
  assert.equal(store.size, 0);
});

test('18. 隐藏面板：清空全部描述符，再次显示不会自动续播', () => {
  const store = new descriptor.PreviewDescriptorStore();
  const candidateId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const parsed = descriptor.parsePreviewBody(PREVIEW_AVAILABLE);
  store.put({
    candidateId,
    recognitionId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    view: parsed.view,
    streamPath: parsed.streamPath,
    expiresAtMs: Date.now() + 60000
  });
  assert.equal(store.size, 1);
  store.clear();
  assert.equal(store.size, 0);
  assert.equal(store.get(candidateId), null);
});

test('19. 切歌：只释放旧候选，新候选仍可播放', () => {
  const store = new descriptor.PreviewDescriptorStore();
  const parsed = descriptor.parsePreviewBody(PREVIEW_AVAILABLE);
  const oldId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const newId = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc';
  for (const candidateId of [oldId, newId]) {
    store.put({
      candidateId,
      recognitionId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
      view: parsed.view,
      streamPath: parsed.streamPath,
      expiresAtMs: Date.now() + 60000
    });
  }
  store.delete(oldId);
  assert.equal(store.get(oldId), null);
  assert.notEqual(store.get(newId), null);
  assert.equal(store.size, 1);
});

test('20. 旧请求不能覆盖新识别：任务或候选变化后丢弃迟到响应', () => {
  assert.equal(descriptor.shouldApplyResult('task-b', 'task-a'), false);
  assert.equal(descriptor.shouldApplyResult('task-b', 'task-b'), true);
  assert.equal(descriptor.shouldApplyResult(null, 'task-b'), false);
  assert.equal(descriptor.shouldApplyResult('task-b', null), false);
});

test('21. Mock 结果不进入真实试听流程', () => {
  assert.equal(descriptor.shouldStartEnrich('SUCCEEDED', true), false);
  assert.equal(descriptor.shouldStartEnrich('SUCCEEDED', false), true);
  assert.equal(descriptor.shouldStartEnrich('NO_MATCH', false), false);
  assert.equal(descriptor.shouldStartEnrich('RUNNING', false), false);
});

test('22. 上传完成与识别成功必须是两种表达', () => {
  const uploaded = descriptor.describeResultState('DONE', false);
  const succeeded = descriptor.describeResultState('SUCCEEDED', false);
  assert.notEqual(uploaded, succeeded);
  assert.match(uploaded, /上传完成/);
  assert.equal(uploaded.includes('识别成功'), false);
  assert.equal(succeeded, '识别成功');
  const states = ['IDLE', 'REQUESTING', 'CAPTURING', 'UPLOADING', 'DONE', 'RECOGNIZING', 'SUCCEEDED', 'NO_MATCH', 'FAILED', 'TIMEOUT', 'ERROR'];
  const texts = states.map((state) => descriptor.describeResultState(state, false));
  assert.equal(new Set(texts).size, states.length);
});

test('23. Mock 状态文案显式标注非真实识别', () => {
  const text = descriptor.describeResultState('SUCCEEDED', true);
  assert.match(text, /Mock/);
  assert.match(text, /非真实识别/);
});

test('24. 播放失败提示：过期/断网/占用/上游故障区分开', () => {
  const expired = descriptor.previewPlaybackErrorText('EXPIRED');
  const network = descriptor.previewPlaybackErrorText('NETWORK');
  const busy = descriptor.previewPlaybackErrorText('BUSY');
  const upstream = descriptor.previewPlaybackErrorText('UPSTREAM');
  assert.equal(new Set([expired, network, busy, upstream]).size, 4);
  assert.equal(descriptor.classifyPlaybackHttpStatus(410), 'EXPIRED');
  assert.equal(descriptor.classifyPlaybackHttpStatus(429), 'BUSY');
  assert.equal(descriptor.classifyPlaybackHttpStatus(503), 'UPSTREAM');
});

test('25. 后端断开时降级：给出可重试提示而不是崩溃', () => {
  const text = descriptor.previewReasonText('PROVIDER_UNREACHABLE');
  assert.match(text, /暂时连不上/);
  assert.equal(descriptor.isRetryablePreviewReason('PROVIDER_UNREACHABLE'), true);
  assert.equal(descriptor.classifyPlaybackHttpStatus(503), 'UPSTREAM');
});

test('26. 发行年只接受合法四位年份', () => {
  assert.equal(descriptor.formatReleaseYear('2003-07-31'), '2003');
  assert.equal(descriptor.formatReleaseYear('1999'), null);
  assert.equal(descriptor.formatReleaseYear('0000-01-01'), null);
  assert.equal(descriptor.formatReleaseYear(null), null);
});

test('27. Apple 商店页链接：固定域名、区域白名单，空标题不生成', () => {
  const url = descriptor.buildStoreSearchUrl({ title: '晴天', artists: ['周杰倫'], region: 'TW' });
  assert.equal(url.startsWith('https://music.apple.com/tw/search?term='), true);
  assert.equal(url.includes(encodeURIComponent('晴天 周杰倫')), true);
  const fallback = descriptor.buildStoreSearchUrl({ title: '晴天', artists: [], region: 'ZZ' });
  assert.equal(fallback.startsWith('https://music.apple.com/cn/search?term='), true);
  assert.equal(descriptor.buildStoreSearchUrl({ title: '   ', artists: [], region: 'TW' }), null);
});

test('28. enrich 响应缺字段时不补造数据', () => {
  const enrich = descriptor.parseEnrichBody({
    matchStatus: 'PARTIAL',
    metadata: { title: '晴天' },
    cover: {},
    provenance: {},
    conflicts: []
  });
  assert.equal(enrich.metadata.artists.length, 0);
  assert.equal(enrich.metadata.album, null);
  assert.equal(enrich.metadata.releaseDate, null);
  assert.equal(enrich.cover.available, false);
  assert.equal(enrich.confidence, null);
});

test('29. 非法 enrich 响应视为解析失败，不猜测状态', () => {
  assert.equal(descriptor.parseEnrichBody(null), null);
  assert.equal(descriptor.parseEnrichBody({ matchStatus: 'UNKNOWN' }), null);
  assert.equal(descriptor.parseEnrichBody({ matchStatus: 'MATCHED' }).metadata.title, null);
  assert.equal(descriptor.parsePreviewBody({ available: 'yes' }), null);
});

test('30. 精确曲目页：优先使用后端下发的 Apple 曲目页，不被搜索页替代', () => {
  const enrich = descriptor.parseEnrichBody({
    ...ENRICH_MATCHED,
    metadata: {
      ...ENRICH_MATCHED.metadata,
      storePageUrl: 'https://music.apple.com/tw/album/%E6%99%B4%E5%A4%A9/535824731?i=535824738&uo=4'
    }
  });
  assert.equal(
    enrich.metadata.storePageUrl,
    'https://music.apple.com/tw/album/%E6%99%B4%E5%A4%A9/535824731?i=535824738&uo=4'
  );
  const resolved = descriptor.resolveStorePageUrl({
    storePageUrl: enrich.metadata.storePageUrl,
    title: '晴天',
    artists: ['周杰倫'],
    region: 'TW'
  });
  assert.equal(resolved.exact, true);
  assert.equal(resolved.url.includes('/album/'), true);
});

test('31. 曲目页白名单：非 https、非 Apple 域名、带凭据一律丢弃并回退搜索页', () => {
  const rejected = [
    'http://music.apple.com/tw/album/x/1?i=2',
    'https://evil.example.com/tw/album/x/1?i=2',
    'https://user:pass@music.apple.com/tw/album/x/1',
    'javascript:alert(1)',
    'not a url'
  ];
  for (const value of rejected) {
    assert.equal(descriptor.sanitizeStorePageUrl(value), null, value);
    const enrich = descriptor.parseEnrichBody({
      ...ENRICH_MATCHED,
      metadata: { ...ENRICH_MATCHED.metadata, storePageUrl: value }
    });
    assert.equal(enrich.metadata.storePageUrl, null);
    const resolved = descriptor.resolveStorePageUrl({
      storePageUrl: enrich.metadata.storePageUrl,
      title: '晴天',
      artists: ['周杰倫'],
      region: 'TW'
    });
    assert.equal(resolved.exact, false);
    assert.equal(resolved.url.startsWith('https://music.apple.com/tw/search?term='), true);
  }
  assert.equal(descriptor.sanitizeStorePageUrl(undefined), null);
});

test('32. 曲目页选路：没有歌名也没有曲目页时不生成任何链接', () => {
  assert.equal(
    descriptor.resolveStorePageUrl({ storePageUrl: null, title: '   ', artists: [], region: 'TW' }),
    null
  );
});
