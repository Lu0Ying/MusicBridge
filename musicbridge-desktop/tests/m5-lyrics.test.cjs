const test = require('node:test');
const assert = require('node:assert/strict');
const { RecognitionClient } = require('../dist-electron/recognitions.js');
const { alignLyricRows, plainLyricLines, lyricUnavailableMessage, lyricVariantSummary } =
  require('../dist-electron/lyrics-layout.js');
const { findActiveLyricIndex } = require('../dist-electron/lyrics-timeline.js');

function makeClient(handler) {
  const calls = [];
  const store = { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 }) };
  const auth = { getAccessToken: () => 'token-1', invalidated: false, invalidateSession() { this.invalidated = true; } };
  const client = new RecognitionClient(store, auth, () => {});
  global.fetch = async (url, options) => {
    const body = options.body ? JSON.parse(options.body) : null;
    calls.push({ url, method: options.method, body });
    return handler(url, options.method, body);
  };
  return { client, calls, auth };
}

const RECORDING_ID = '22222222-2222-4222-8222-222222222222';
const variant = {
  available: true,
  recordingId: RECORDING_ID,
  kind: 'TRANSLATION',
  language: 'en',
  provider: 'argos',
  scheme: null,
  sourceLyricsId: 'orig-1',
  plainText: 'Hello\nWorld',
  synced: true,
  lines: [
    { lineNo: 1, startMs: 0, endMs: null, text: 'Hello' },
    { lineNo: 2, startMs: 3000, endMs: null, text: 'World' }
  ],
  partial: false,
  failedLineNos: [],
  reason: null,
  detail: null,
  retryAfterSeconds: null,
  cached: false
};

test('M5 客户端：翻译/音译/已保存变体端点与解析', async () => {
  const { client, calls } = makeClient((url, method) => {
    if (url.includes('/lyrics/variants')) {
      return new Response(JSON.stringify({ translation: variant, transliteration: null }), { status: 200 });
    }
    if (url.includes('/lyrics/translate')) {
      return new Response(JSON.stringify(variant), { status: 200 });
    }
    if (url.includes('/lyrics/transliterate')) {
      return new Response(JSON.stringify({
        ...variant, kind: 'TRANSLITERATION', language: 'zh-CN', provider: 'icu4j', scheme: 'PINYIN',
        plainText: 'ni hao\nshi jie', lines: [
          { lineNo: 1, startMs: 0, endMs: null, text: 'ni hao' },
          { lineNo: 2, startMs: 3000, endMs: null, text: 'shi jie' }
        ], cached: true
      }), { status: 200 });
    }
    return new Response('{}', { status: 404 });
  });

  const variants = await client.getLyricsVariants(RECORDING_ID);
  assert.equal(variants.ok, true);
  assert.equal(variants.variants.translation.synced, true);
  assert.equal(variants.variants.translation.lines[1].startMs, 3000);
  assert.equal(variants.variants.transliteration, null);
  assert.equal(calls[0].method, 'GET');
  assert.match(calls[0].url, /\/lyrics\/variants$/);

  const translated = await client.translateLyrics(RECORDING_ID, 'en');
  assert.equal(translated.ok, true);
  assert.equal(translated.variant.kind, 'TRANSLATION');
  assert.equal(calls[1].method, 'POST');
  assert.deepEqual(calls[1].body, { targetLanguage: 'en' });

  const transliterated = await client.transliterateLyrics(RECORDING_ID);
  assert.equal(transliterated.ok, true);
  assert.equal(transliterated.variant.scheme, 'PINYIN');
  assert.equal(transliterated.variant.cached, true);
  assert.equal(calls[2].method, 'POST');
});

test('M5 客户端：设置保存翻译 Provider/目标语言/DeepL Key 且读取不回显密钥', async () => {
  let stored = {
    lyrics: { language: 'zh-CN', preferSynced: true },
    translation: { provider: 'argos', targetLanguage: 'zh-CN', deeplKeyConfigured: false },
    providers: [{ providerId: 'deepl', capability: 'TRANSLATION', enabled: false, priority: 200,
      configReady: false, missingConfigItems: ['api-key'], runtimeDisabled: false, runtimeDisableReason: null }]
  };
  const { client, calls } = makeClient((url, method, body) => {
    if (method === 'PUT') {
      stored = {
        ...stored,
        translation: {
          provider: body.translation.provider,
          targetLanguage: body.translation.targetLanguage,
          deeplKeyConfigured: Boolean(body.translation.deeplApiKey)
        },
        providers: [{ ...stored.providers[0], enabled: true, configReady: true, missingConfigItems: [] }]
      };
      return new Response(JSON.stringify(stored), { status: 200 });
    }
    return new Response(JSON.stringify(stored), { status: 200 });
  });

  const saved = await client.updateSettings(
    { language: 'zh-CN', preferSynced: true },
    [{ providerId: 'deepl', enabled: true, priority: 200 }],
    { provider: 'deepl', targetLanguage: 'ja', deeplApiKey: 'test-write-only-key' }
  );
  assert.equal(saved.ok, true);
  assert.equal(saved.settings.translation.provider, 'deepl');
  assert.equal(saved.settings.translation.targetLanguage, 'ja');
  assert.equal(saved.settings.translation.deeplKeyConfigured, true);
  assert.equal(JSON.stringify(saved).includes('test-write-only-key'), false);
  assert.equal(calls[0].body.translation.deeplApiKey, 'test-write-only-key');

  const reloaded = await client.getSettings();
  assert.equal(reloaded.ok, true);
  assert.equal(reloaded.settings.translation.deeplKeyConfigured, true);
  assert.equal(JSON.stringify(reloaded).includes('test-write-only-key'), false);
});

test('M5 设置兼容旧响应：缺少 translation 时使用默认 Argos/zh-CN', async () => {
  const { client } = makeClient(() => new Response(JSON.stringify({
    lyrics: { language: 'zh-CN', preferSynced: true },
    providers: []
  }), { status: 200 }));
  const outcome = await client.getSettings();
  assert.equal(outcome.ok, true);
  assert.equal(outcome.settings.translation.provider, 'argos');
  assert.equal(outcome.settings.translation.targetLanguage, 'zh-CN');
  assert.equal(outcome.settings.translation.deeplKeyConfigured, false);
});

test('M5 客户端：仅读取已保存变体不会自动发起翻译/音译请求', async () => {
  const { client, calls } = makeClient(() => new Response(JSON.stringify({
    available: true, recordingId: RECORDING_ID, lyricsId: 'l1', source: 'lrclib',
    sourceRecordId: '1', language: 'zh-CN', plainText: null, synced: true,
    lines: [{ lineNo: 1, startMs: 0, endMs: null, text: '你好' }],
    reason: null, detail: null, retryAfterSeconds: null
  }), { status: 200 }));
  await client.getLyrics(RECORDING_ID);
  assert.equal(calls.every((call) => call.method === 'GET'), true);
});

test('M5 多语言逐行对齐：原文/翻译/音译按 lineNo 关联并保留时间戳', () => {
  const original = [
    { lineNo: 1, startMs: 0, endMs: null, text: '你好' },
    { lineNo: 2, startMs: 3000, endMs: null, text: '世界' }
  ];
  const rows = alignLyricRows(
    original,
    null,
    [{ lineNo: 1, text: 'Hello' }, { lineNo: 2, text: 'World' }],
    [{ lineNo: 1, text: 'ni hao' }, { lineNo: 2, text: 'shi jie' }]
  );
  assert.equal(rows.length, 2);
  assert.equal(rows[0].original, '你好');
  assert.equal(rows[0].translation, 'Hello');
  assert.equal(rows[0].transliteration, 'ni hao');
  assert.equal(rows[0].startMs, 0);
  assert.equal(rows[1].startMs, 3000);
  assert.equal(rows[1].translationMissing, false);
});

test('M5 部分行失败不丢失原文行，普通歌词也按行对齐', () => {
  const original = [
    { lineNo: 1, startMs: 0, endMs: null, text: '你好' },
    { lineNo: 2, startMs: 3000, endMs: null, text: '世界' }
  ];
  const partial = alignLyricRows(original, null, [{ lineNo: 1, text: 'Hello' }], null);
  assert.equal(partial.length, 2);
  assert.equal(partial[1].original, '世界');
  assert.equal(partial[1].translation, null);
  assert.equal(partial[1].translationMissing, true);

  const plain = alignLyricRows([], '第一行\n\n第二行', [{ lineNo: 2, text: 'Line two' }], null);
  assert.equal(plain.length, 2);
  assert.equal(plain[0].lineNo, 1);
  assert.equal(plain[0].startMs, null);
  assert.equal(plain[1].original, '第二行');
  assert.equal(plain[1].translation, 'Line two');
  const lines = plainLyricLines('A\n\n B ');
  assert.deepEqual(lines.map((line) => line.text), ['A', 'B']);
});

test('M5 时间轴高亮与行点击跳转依据原文时间戳', () => {
  const rows = alignLyricRows(
    [
      { lineNo: 1, startMs: 0, endMs: null, text: 'A' },
      { lineNo: 2, startMs: 3000, endMs: null, text: 'B' }
    ],
    null,
    [{ lineNo: 1, text: '甲' }, { lineNo: 2, text: '乙' }],
    null
  );
  assert.equal(findActiveLyricIndex(rows, 0), 0);
  assert.equal(findActiveLyricIndex(rows, 2999), 0);
  assert.equal(findActiveLyricIndex(rows, 3000), 1);
  assert.equal(rows[1].startMs, 3000);
});

test('M5 状态文案与摘要：可用、不可用、限流、模型缺失与部分失败', () => {
  assert.equal(lyricUnavailableMessage('NO_LYRICS', null, null), '未找到匹配歌词。');
  assert.equal(lyricUnavailableMessage('API_KEY_MISSING', null, null), 'DeepL 未配置 API Key。');
  assert.match(lyricUnavailableMessage('MODEL_MISSING', '缺少 zh->en', null), /缺少 zh->en/);
  assert.match(lyricUnavailableMessage('UPSTREAM_LIMITED', null, 7), /7/);
  assert.match(lyricVariantSummary({
    kind: 'TRANSLATION', language: 'en', scheme: null, provider: 'argos', cached: true, partial: true
  }), /翻译.*en.*argos.*已缓存.*部分行失败/);
  assert.match(lyricVariantSummary({
    kind: 'TRANSLITERATION', language: 'ja-JP', scheme: 'ROMAJI', provider: 'icu4j', cached: false, partial: false
  }), /音译.*ROMAJI.*icu4j.*已生成/);
});
