const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { RecognitionClient } = require('../dist-electron/recognitions.js');
const {
  canGenerateAiDraft,
  draftStatusLabel,
  draftTypeLabel,
  shouldShowRetry,
  describeUserError
} = require('../dist-electron/error-policy.js');

const RECORDING_ID = '22222222-2222-4222-8222-222222222222';
const DRAFT_ID = '55555555-5555-4555-8555-555555555555';
const TASK_ID = '33333333-3333-4333-8333-333333333333';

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

const draftJson = (overrides = {}) => ({
  draftId: DRAFT_ID,
  recordingId: RECORDING_ID,
  type: 'AI_DRAFT',
  status: 'DRAFT',
  content: '原创歌词\n第二行',
  targetLanguage: 'zh-CN',
  providerId: 'openai-compatible',
  model: 'test-model',
  theme: '雨夜归途',
  mood: '安静',
  style: '民谣',
  structure: '主歌/副歌',
  createdAt: '2026-12-24T12:00:00Z',
  updatedAt: '2026-12-24T12:00:00Z',
  ...overrides
});

test('M7 AI 草稿入口默认关闭，未配置/输入不完整/生成中均不可触发', () => {
  assert.deepEqual(canGenerateAiDraft({
    enabled: false, providerReady: true, generating: false, theme: '雨夜', targetLanguage: 'zh-CN'
  }), { ok: false, reason: 'AI_FEATURE_DISABLED' });
  assert.equal(canGenerateAiDraft({
    enabled: true, providerReady: false, generating: false, theme: '雨夜', targetLanguage: 'zh-CN'
  }).reason, 'AI_PROVIDER_NOT_CONFIGURED');
  assert.equal(canGenerateAiDraft({
    enabled: true, providerReady: true, generating: true, theme: '雨夜', targetLanguage: 'zh-CN'
  }).reason, 'AI_GENERATION_IN_PROGRESS');
  assert.equal(canGenerateAiDraft({
    enabled: true, providerReady: true, generating: false, theme: ' ', targetLanguage: 'zh-CN'
  }).reason, 'AI_INPUT_INVALID');
  assert.equal(canGenerateAiDraft({
    enabled: true, providerReady: true, generating: false, theme: '雨夜', targetLanguage: 'zh-CN'
  }).ok, true);
  assert.equal(draftStatusLabel('DRAFT'), 'AI 草稿（未确认）');
  assert.equal(draftStatusLabel('EDITED'), 'AI 草稿（已编辑）');
  assert.equal(draftTypeLabel('AI_DRAFT'), 'AI 草稿');
  assert.equal(draftTypeLabel('ORIGINAL'), '非 AI 草稿');
});

test('M7 错误展示策略：仅可重试且有处理入口时展示重试', () => {
  assert.equal(shouldShowRetry({ code: 'AI_RATE_LIMITED', retryable: true }, true), true);
  assert.equal(shouldShowRetry({ code: 'AI_RATE_LIMITED', retryable: true }, false), false);
  assert.equal(shouldShowRetry({ code: 'AI_FEATURE_DISABLED', retryable: false }, true), false);
  assert.match(describeUserError({ code: 'NO_LYRICS', message: '暂未找到这首歌曲的歌词。', retryable: false }, '加载'),
    /暂未找到这首歌曲的歌词。.*NO_LYRICS.*不可重试/);
  assert.match(describeUserError({ kind: 'TIMEOUT', message: '请求超时', retryable: true }),
    /请求超时.*TIMEOUT.*可重试/);
});

test('M7 客户端：AI 设置默认关闭、写密钥不回显且不进入响应对象', async () => {
  const stored = {
    lyrics: { language: 'zh-CN', preferSynced: true },
    translation: { provider: 'argos', targetLanguage: 'zh-CN', deeplKeyConfigured: false },
    aiLyrics: {
      enabled: false,
      provider: 'openai-compatible',
      model: null,
      baseUrl: null,
      apiKeyConfigured: false,
      providerReady: false,
      providerEnabled: false,
      missingConfigItems: ['base-url', 'model', 'api-key']
    },
    providers: []
  };
  const { client, calls } = makeClient((url, method, body) => {
    if (method === 'PUT') {
      return new Response(JSON.stringify({
        ...stored,
        aiLyrics: {
          ...stored.aiLyrics,
          enabled: true,
          model: body.aiLyrics.model,
          baseUrl: body.aiLyrics.baseUrl,
          apiKeyConfigured: Boolean(body.aiLyrics.apiKey),
          providerReady: true,
          providerEnabled: true,
          missingConfigItems: [],
          apiKey: 'must-not-be-returned'
        }
      }), { status: 200 });
    }
    return new Response(JSON.stringify({
      ...stored,
      aiLyrics: { ...stored.aiLyrics, apiKey: 'must-not-be-returned' }
    }), { status: 200 });
  });

  const got = await client.getSettings();
  assert.equal(got.ok, true);
  assert.equal(got.settings.aiLyrics.enabled, false);
  assert.equal(JSON.stringify(got.settings).includes('must-not-be-returned'), false);

  const saved = await client.updateSettings(
    { language: 'zh-CN', preferSynced: true }, [],
    { provider: 'argos', targetLanguage: 'zh-CN' },
    { enabled: true, baseUrl: 'https://llm.test/v1', model: 'test-model', apiKey: 'write-only-key' }
  );
  assert.equal(saved.ok, true);
  assert.equal(saved.settings.aiLyrics.enabled, true);
  assert.equal(saved.settings.aiLyrics.apiKeyConfigured, true);
  assert.equal(calls[1].body.aiLyrics.apiKey, 'write-only-key');
  assert.equal(JSON.stringify(saved.settings).includes('write-only-key'), false);
});

test('M7 客户端：主动生成/列表/详情/编辑/删除路径与草稿标识解析', async () => {
  const { client, calls } = makeClient((url, method) => {
    if (url.endsWith('/lyrics-drafts') && method === 'POST') {
      return new Response(JSON.stringify(draftJson()), { status: 201 });
    }
    if (url.includes('/api/v1/lyrics-drafts?page=0&size=20&recordingId=')) {
      return new Response(JSON.stringify({
        items: [draftJson()], page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (url.endsWith(`/lyrics-drafts/${DRAFT_ID}`) && method === 'GET') {
      return new Response(JSON.stringify(draftJson()), { status: 200 });
    }
    if (url.endsWith(`/lyrics-drafts/${DRAFT_ID}`) && method === 'PATCH') {
      return new Response(JSON.stringify(draftJson({ status: 'EDITED', content: '修改后的原创草稿' })), { status: 200 });
    }
    if (url.endsWith(`/lyrics-drafts/${DRAFT_ID}`) && method === 'DELETE') {
      return new Response(null, { status: 204 });
    }
    return new Response('{}', { status: 404 });
  });

  const generated = await client.generateLyricsDraft({
    recordingId: RECORDING_ID, theme: '雨夜归途', targetLanguage: 'zh-CN',
    mood: '安静', style: '民谣', structure: '主歌/副歌'
  });
  assert.equal(generated.ok, true);
  assert.equal(generated.draft.type, 'AI_DRAFT');
  assert.equal(generated.draft.status, 'DRAFT');
  assert.equal(calls[0].method, 'POST');
  assert.equal(calls[0].body.theme, '雨夜归途');
  assert.equal(calls[0].body.recordingId, RECORDING_ID);

  const list = await client.listLyricsDrafts(0, 20, RECORDING_ID);
  assert.equal(list.ok, true);
  assert.equal(list.page.items[0].draftId, DRAFT_ID);
  assert.match(calls[1].url, /recordingId=/);

  const got = await client.getLyricsDraft(DRAFT_ID);
  assert.equal(got.ok, true);
  const updated = await client.updateLyricsDraft(DRAFT_ID, '修改后的原创草稿');
  assert.equal(updated.draft.status, 'EDITED');
  assert.deepEqual(calls[3].body, { content: '修改后的原创草稿' });
  const deleted = await client.deleteLyricsDraft(DRAFT_ID);
  assert.equal(deleted.ok, true);
});

test('M7 客户端：生成错误结构解析（默认关闭不可重试 / 限流可重试带详情 / 不伪造草稿）', async () => {
  const responses = [
    {
      status: 403,
      body: {
        code: 'AI_FEATURE_DISABLED', message: 'AI 歌词草稿生成功能未启用，请先在设置中主动开启。',
        retryable: false, details: {}, source: 'ai-lyrics', timestamp: '2026-12-24T12:00:00Z'
      }
    },
    {
      status: 429,
      body: {
        code: 'AI_RATE_LIMITED', message: '模型服务请求过于频繁，请稍后重试。',
        retryable: true, details: { retryAfterSeconds: 9 }, source: 'ai-lyrics',
        timestamp: '2026-12-24T12:00:00Z'
      }
    }
  ];
  const { client } = makeClient(() => {
    const next = responses.shift();
    return new Response(JSON.stringify(next.body), { status: next.status });
  });
  const disabled = await client.generateLyricsDraft({ theme: '雨夜', targetLanguage: 'zh-CN' });
  assert.equal(disabled.ok, false);
  assert.equal(disabled.draft, null);
  assert.equal(disabled.error.kind, 'AI_FEATURE_DISABLED');
  assert.equal(disabled.error.retryable, false);
  assert.equal(disabled.error.source, 'ai-lyrics');
  assert.equal(disabled.error.timestamp, '2026-12-24T12:00:00Z');
  assert.equal(shouldShowRetry(disabled.error, true), false);

  const limited = await client.generateLyricsDraft({ theme: '雨夜', targetLanguage: 'zh-CN' });
  assert.equal(limited.ok, false);
  assert.equal(limited.error.kind, 'AI_RATE_LIMITED');
  assert.equal(limited.error.retryable, true);
  assert.equal(limited.error.details.retryAfterSeconds, 9);
  assert.equal(shouldShowRetry(limited.error, true), true);
});

test('M7/M1–M6 客户端：任务 Mock 标记、歌词持久化提示与各模块错误字段解析', async () => {
  const { client } = makeClient((url) => {
    if (url.endsWith(`/recognitions/${TASK_ID}`)) {
      return new Response(JSON.stringify({
        recognitionId: TASK_ID, status: 'FAILED', inputType: 'RAW_AUDIO', providerId: 'audd',
        mock: false, cacheHit: false, stale: false, externalCalls: 1, switches: 0,
        candidates: [],
        error: {
          code: 'PROVIDER_CONFIG_ERROR', message: '尚未配置音乐识别服务，请先完成配置。',
          retryable: false, details: { missingConfigItems: ['api-key'] }, source: 'recognition',
          timestamp: '2026-12-24T12:00:00Z'
        }
      }), { status: 200 });
    }
    if (url.endsWith('/lyrics')) {
      return new Response(JSON.stringify({
        available: true, recordingId: RECORDING_ID, lyricsId: 'l1', source: 'lrclib',
        sourceRecordId: '1', language: 'zh-CN', plainText: '歌词', synced: true,
        lines: [{ lineNo: 1, startMs: 0, endMs: null, text: '歌词' }],
        reason: null, detail: null, retryAfterSeconds: null,
        error: null, persisted: false,
        persistenceError: {
          code: 'LYRICS_PERSIST_FAILED', message: '歌词已获取，但保存到本地失败，本次仍可查看。',
          retryable: true, details: {}, source: 'lyrics', timestamp: '2026-12-24T12:00:00Z'
        }
      }), { status: 200 });
    }
    if (url.includes('/lyrics/translate')) {
      return new Response(JSON.stringify({
        available: false, recordingId: RECORDING_ID, kind: 'TRANSLATION', language: 'en',
        provider: 'deepl', scheme: null, sourceLyricsId: null, plainText: null, synced: false,
        lines: [], partial: false, failedLineNos: [], reason: 'API_KEY_MISSING',
        detail: 'DeepL 未配置 API Key', retryAfterSeconds: null, cached: false,
        error: {
          code: 'API_KEY_MISSING', message: '尚未配置 DeepL API Key，请在设置中填写。',
          retryable: false, details: {}, source: 'translation', timestamp: '2026-12-24T12:00:00Z'
        },
        persisted: false, persistenceError: null
      }), { status: 200 });
    }
    if (url.endsWith(`/recordings/${RECORDING_ID}/sources`)) {
      return new Response(JSON.stringify({
        recordingId: RECORDING_ID, downloadAvailable: false,
        downloadUnavailableReason: 'NO_DOWNLOAD_SOURCE',
        downloadUnavailableDetail: 'no source', retryAfterSeconds: null,
        downloadSources: [], capabilities: [],
        error: {
          code: 'NO_DOWNLOAD_SOURCE', message: '当前歌曲没有可用的合法完整音乐下载来源。',
          retryable: false, details: {}, source: 'download', timestamp: '2026-12-24T12:00:00Z'
        }
      }), { status: 200 });
    }
    return new Response('{}', { status: 404 });
  });

  const task = await client.get(TASK_ID);
  assert.equal(task.task.mock, false);
  assert.equal(task.task.error.code, 'PROVIDER_CONFIG_ERROR');
  assert.equal(task.task.error.retryable, false);
  assert.equal(task.task.error.details.missingConfigItems[0], 'api-key');

  const lyrics = await client.getLyrics(RECORDING_ID);
  assert.equal(lyrics.lyrics.persisted, false);
  assert.equal(lyrics.lyrics.persistenceError.code, 'LYRICS_PERSIST_FAILED');
  assert.equal(shouldShowRetry(lyrics.lyrics.persistenceError, true), true);

  const translated = await client.translateLyrics(RECORDING_ID);
  assert.equal(translated.variant.available, false);
  assert.equal(translated.variant.error.code, 'API_KEY_MISSING');
  assert.equal(shouldShowRetry(translated.variant.error, true), false);

  const sources = await client.getRecordingSources(RECORDING_ID);
  assert.equal(sources.sources.error.code, 'NO_DOWNLOAD_SOURCE');
  assert.equal(sources.sources.error.retryable, false);
});

test('M7 安全边界：preload 不回显密钥，IPC 只转发写操作；LyricsViewer 使用独立 AI 草稿区域', () => {
  const root = path.join(__dirname, '..');
  const preload = fs.readFileSync(path.join(root, 'electron', 'preload.ts'), 'utf-8');
  const main = fs.readFileSync(path.join(root, 'electron', 'main.ts'), 'utf-8');
  const viewer = fs.readFileSync(path.join(root, 'src', 'components', 'LyricsViewer.tsx'), 'utf-8');
  const settings = fs.readFileSync(path.join(root, 'src', 'components', 'SettingsSection.tsx'), 'utf-8');
  assert.match(preload, /generateLyricsDraft/);
  assert.equal(/getApiKey|readApiKey/.test(preload), false);
  assert.match(main, /aiLyrics\.apiKey/);
  assert.match(viewer, /AI 原创歌词草稿/);
  assert.match(viewer, /AI_DRAFT/);
  assert.match(viewer, /不会写入或覆盖原歌词/);
  assert.match(viewer, /canGenerateAiDraft/);
  assert.match(settings, /AI 歌词生成默认关闭/);
  assert.match(settings, /type="password"/);
});
