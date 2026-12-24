#!/usr/bin/env node
/* M8 端到端验收：本地受控桩服务 + 真实后端 + 真实桌面端下载管理器模块 + MySQL 8.4。
 * 所有第三方服务均为本机 HTTP 桩（AudD/LRCLIB/iTunes/Internet Archive/DeepL/OpenAI-compatible），
 * 不代表真实第三方服务验证；报告必须明确标注为「桩测试通过」。 */
const http = require('node:http');
const net = require('node:net');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, spawnSync } = require('node:child_process');
const Module = require('node:module');

const ROOT = path.resolve(__dirname, '..');
const JAR = process.env.M8_BACKEND_JAR || path.join(ROOT, 'musicbridge-backend', 'target', 'musicbridge-backend-0.1.0-SNAPSHOT.jar');
const MYSQL_URL = process.env.M8_MYSQL_URL
  || 'jdbc:mysql://127.0.0.1:3306/musicbridge_m8_e2e?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true';
const MYSQL_USER = process.env.M8_MYSQL_USER || 'musicbridge';
const MYSQL_PASSWORD = process.env.M8_MYSQL_PASSWORD || 'testpass';

const REAL_LRCLIB = process.env.M8_REAL_LRCLIB === 'true';
const REAL_ITUNES = process.env.M8_REAL_ITUNES === 'true';
const report = {
  flows: {}, checks: [],
  lrclib: REAL_LRCLIB ? 'real https://lrclib.net/api' : 'local stub',
  itunes: REAL_ITUNES ? 'real https://itunes.apple.com' : 'local stub',
  stubServices: [
    'AudD', REAL_LRCLIB ? null : 'LRCLIB', REAL_ITUNES ? null : 'iTunes',
    'Internet Archive', 'DeepL', 'OpenAI-compatible'
  ].filter(Boolean)
};
function check(name, condition, detail = '') {
  report.checks.push({ name, passed: Boolean(condition), detail });
  if (!condition) {
    throw new Error(`验收断言失败: ${name}${detail ? ` (${detail})` : ''}`);
  }
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { encoding: 'utf-8', ...options });
  if (result.status !== 0) {
    throw new Error(`${command} ${args.join(' ')} 失败: ${result.stderr || result.stdout}`);
  }
  return result.stdout;
}

function findFreePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(() => resolve(port));
    });
  });
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = [];
    req.on('data', (chunk) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks)));
  });
}

const AUDIO_BYTES = Buffer.concat([Buffer.from('ID3'), Buffer.alloc(4096, 0x11)]);

function startStub() {
  const state = { deeplFail: false, auddCalls: 0, lrclibCalls: 0, archiveDownloadCalls: 0, openaiCalls: 0 };
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    const body = await readBody(req);
    const json = (status, value, extraHeaders = {}) => {
      res.writeHead(status, { 'Content-Type': 'application/json', ...extraHeaders });
      res.end(JSON.stringify(value));
    };
    if (url.pathname === '/audd' && req.method === 'POST') {
      state.auddCalls += 1;
      return json(200, {
        status: 'success',
        result: {
          title: '晴天',
          artist: REAL_ITUNES ? '周杰倫' : '周杰伦',
          artists: [REAL_ITUNES ? '周杰倫' : '周杰伦'],
          album: REAL_ITUNES ? '葉惠美' : '叶惠美',
          release_date: '2003-07-31', duration: 269, confidence: 0.92,
          isrc: 'TWK970300101', apple_music: { id: '123456789' }
        }
      });
    }
    if (url.pathname === '/lrclib/search' && req.method === 'GET') {
      state.lrclibCalls += 1;
      return json(200, [{
        id: 1001, trackName: '晴天', artistName: REAL_ITUNES ? '周杰倫' : '周杰伦', albumName: REAL_ITUNES ? '葉惠美' : '叶惠美', duration: 269,
        plainLyrics: '故事的小黄花\n从出生那年就飘着',
        syncedLyrics: '[00:00.00] 故事的小黄花\n[00:05.50] 从出生那年就飘着',
        instrumental: false
      }]);
    }
    if (url.pathname === '/itunes/search' && req.method === 'GET') {
      return json(200, {
        results: [{
          trackId: 123456789, trackName: '晴天', artistName: '周杰伦', collectionName: '叶惠美',
          releaseDate: '2003-07-31T00:00:00Z', trackTimeMillis: 269000,
          artworkUrl100: `http://127.0.0.1:${server.address().port}/cover/100x100bb.jpg`,
          previewUrl: `http://127.0.0.1:${server.address().port}/preview.m4a`,
          country: 'TW', trackViewUrl: 'https://music.apple.com/tw/album/123456789'
        }]
      });
    }
    if (url.pathname.startsWith('/cover/') && req.method === 'GET') {
      res.writeHead(200, { 'Content-Type': 'image/jpeg' });
      res.end(Buffer.from([0xff, 0xd8, 0xff, 0xd9]));
      return;
    }
    if (url.pathname === '/archiveorg/advancedsearch.php' && req.method === 'GET') {
      return json(200, {
        response: {
          docs: [{
            identifier: 'item-clear', title: '晴天', creator: REAL_ITUNES ? '周杰倫' : '周杰伦',
            licenseurl: 'https://creativecommons.org/licenses/by/4.0/'
          }]
        }
      });
    }
    if (url.pathname === '/archiveorg/metadata/item-clear' && req.method === 'GET') {
      return json(200, {
        metadata: {
          identifier: 'item-clear', title: '晴天', creator: REAL_ITUNES ? '周杰倫' : '周杰伦',
          licenseurl: 'https://creativecommons.org/licenses/by/4.0/'
        },
        files: [{
          name: 'qingtian.mp3', format: 'VBR MP3', size: AUDIO_BYTES.length, source: 'original'
        }]
      });
    }
    if (url.pathname === '/archiveorg/download/item-clear/qingtian.mp3' && req.method === 'GET') {
      state.archiveDownloadCalls += 1;
      res.writeHead(200, {
        'Content-Type': 'audio/mpeg',
        'Content-Length': String(AUDIO_BYTES.length)
      });
      res.end(AUDIO_BYTES);
      return;
    }
    if (url.pathname === '/deepl/v2/translate' && req.method === 'POST') {
      if (state.deeplFail) {
        return json(503, { message: 'stub deepl failure' });
      }
      const payload = JSON.parse(body.toString('utf-8'));
      const lines = Array.isArray(payload.text) ? payload.text : [];
      return json(200, { translations: lines.map((line) => ({ text: `[译]${line}` })) });
    }
    if (url.pathname === '/openai/chat/completions' && req.method === 'POST') {
      state.openaiCalls += 1;
      return json(200, {
        model: 'stub-model',
        choices: [{ message: { content: '原创歌词草稿第一行\n原创歌词草稿第二行' } }]
      });
    }
    return json(404, { error: 'stub route not found', path: url.pathname });
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => resolve({ server, state, port: server.address().port }));
  });
}

function makeWav() {
  const sampleRate = 16000;
  const frames = sampleRate;
  const dataSize = frames * 2;
  const buffer = Buffer.alloc(44 + dataSize);
  buffer.write('RIFF', 0);
  buffer.writeUInt32LE(36 + dataSize, 4);
  buffer.write('WAVE', 8);
  buffer.write('fmt ', 12);
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20);
  buffer.writeUInt16LE(1, 22);
  buffer.writeUInt32LE(sampleRate, 24);
  buffer.writeUInt32LE(sampleRate * 2, 28);
  buffer.writeUInt16LE(2, 32);
  buffer.writeUInt16LE(16, 34);
  buffer.write('data', 36);
  buffer.writeUInt32LE(dataSize, 40);
  for (let i = 0; i < frames; i += 1) {
    const sample = Math.round(Math.sin((2 * Math.PI * 440 * i) / sampleRate) * 8000);
    buffer.writeInt16LE(sample, 44 + i * 2);
  }
  return buffer;
}

async function main() {
  const stub = await startStub();
  const backendPort = await findFreePort();
  const baseUrl = `http://127.0.0.1:${backendPort}`;
  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-m8-e2e-'));
  const logPath = path.join(tmpRoot, 'backend.log');
  const logStream = fs.createWriteStream(logPath);
  const backend = spawn('java', ['-jar', JAR], {
    cwd: path.dirname(JAR),
    env: {
      ...process.env,
      MB_PROFILE: 'mvp',
      MB_SERVER_PORT: String(backendPort),
      MYSQL_URL,
      MYSQL_USER,
      MYSQL_PASSWORD,
      MUSICBRIDGE_LOCAL_USERNAME: 'local',
      MUSICBRIDGE_LOCAL_PASSWORD: 'e2e-pass',
      MUSICBRIDGE_LOCAL_USER_ID: 'local-user',
      AUDD_RECOGNITION_ENABLED: 'true',
      AUDD_API_KEY: 'stub-audd-token',
      AUDD_BASE_URL: `http://127.0.0.1:${stub.port}/audd`,
      LRCLIB_ENABLED: 'true',
      ...(REAL_LRCLIB ? {} : { LRCLIB_BASE_URL: `http://127.0.0.1:${stub.port}/lrclib` }),
      ITUNES_ENABLED: 'true',
      ...(REAL_ITUNES ? {} : { ITUNES_BASE_URL: `http://127.0.0.1:${stub.port}/itunes` }),
      MUSICBRAINZ_ENABLED: 'false',
      ARCHIVE_ORG_ENABLED: 'true',
      ARCHIVE_ORG_BASE_URL: `http://127.0.0.1:${stub.port}/archiveorg`,
      ARGOS_ENABLED: 'false',
      DEEPL_ENABLED: 'true',
      DEEPL_API_KEY: 'stub-deepl-key',
      DEEPL_BASE_URL: `http://127.0.0.1:${stub.port}/deepl`,
      PREVIEW_TERMS_VERIFIED: 'false'
    },
    stdio: ['ignore', 'pipe', 'pipe']
  });
  backend.stdout.on('data', (chunk) => logStream.write(chunk));
  backend.stderr.on('data', (chunk) => logStream.write(chunk));

  let sessionToken = null;
  const request = async (method, apiPath, { token = sessionToken, body, headers = {}, raw = false } = {}) => {
    const init = { method, headers: { Accept: 'application/json', ...headers } };
    if (token) init.headers.Authorization = `Bearer ${token}`;
    if (body !== undefined && !(body instanceof FormData)) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(body);
    } else if (body instanceof FormData) {
      init.body = body;
    }
    const response = await fetch(`${baseUrl}${apiPath}`, init);
    if (raw) return response;
    const text = await response.text();
    let parsed = null;
    try { parsed = text ? JSON.parse(text) : null; } catch { parsed = text; }
    return { status: response.status, body: parsed, headers: response.headers };
  };

  try {
    // wait for backend
    let ready = false;
    for (let i = 0; i < 120; i += 1) {
      try {
        const response = await fetch(`${baseUrl}/ready`);
        if (response.ok) { ready = true; break; }
      } catch { /* retry */ }
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    check('后端启动并通过 /ready', ready, logPath);

    const login = await request('POST', '/api/v1/auth/login', {
      token: null, body: { username: 'local', password: 'e2e-pass' }
    });
    check('登录成功', login.status === 200 && login.body.token, JSON.stringify(login.body));
    sessionToken = login.body.token;

    const pairing = await request('GET', '/api/v1/extension-pairing');
    check('桌面端可读取扩展配对令牌', pairing.status === 200 && pairing.body.token, JSON.stringify(pairing.body));
    const extensionToken = pairing.body.token;
    const extHeaders = { Origin: 'chrome-extension://m8e2etestextensionid' };

    // 安全边界检查
    const noToken = await request('GET', '/api/v1/extension/status', { token: null });
    check('扩展接口缺少配对令牌返回 401', noToken.status === 401);
    const webOrigin = await request('GET', '/api/v1/extension/status', {
      token: null, headers: { ...extHeaders, Origin: 'https://evil.example', 'X-MusicBridge-Extension-Token': extensionToken }
    });
    check('扩展接口拒绝网页 Origin', webOrigin.status === 403);

    // ---------------- Flow A ----------------
    const extStatus = await request('GET', '/api/v1/extension/status', {
      token: null, headers: { ...extHeaders, 'X-MusicBridge-Extension-Token': extensionToken }
    });
    check('扩展连接状态可用', extStatus.status === 200 && extStatus.body.connected === true
      && extStatus.body.userId === 'local-user', JSON.stringify(extStatus.body));

    const clientContextId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
    const contextPayload = {
      clientContextId,
      pageTitle: '网页视频标题（非歌曲名）',
      pageUrl: 'https://example.com/watch?v=m8',
      videoTitle: 'M8 演示视频标题',
      playbackPositionMs: 42000,
      capturedAt: new Date().toISOString()
    };
    const createdContext = await request('POST', '/api/v1/extension/contexts', {
      token: null,
      headers: { ...extHeaders, 'X-MusicBridge-Extension-Token': extensionToken },
      body: contextPayload
    });
    check('扩展提交网页上下文 201', createdContext.status === 201
      && createdContext.body.context.pageOrigin === 'https://example.com'
      && createdContext.body.context.videoTitle === 'M8 演示视频标题'
      && createdContext.body.context.playbackPositionMs === 42000, JSON.stringify(createdContext.body));
    const duplicateContext = await request('POST', '/api/v1/extension/contexts', {
      token: null,
      headers: { ...extHeaders, 'X-MusicBridge-Extension-Token': extensionToken },
      body: contextPayload
    });
    check('重复发送网页上下文幂等去重', duplicateContext.status === 200
      && duplicateContext.body.deduplicated === true
      && duplicateContext.body.context.id === createdContext.body.context.id);
    const contextId = createdContext.body.context.id;

    const consent = await request('POST', '/api/v1/consents', {
      body: { scope: 'CAPTURE_LOOPBACK', purpose: 'M8 端到端系统声音采集测试', retentionDays: 1 }
    });
    check('创建采集授权', consent.status === 201 && consent.body.id, JSON.stringify(consent.body));
    const form = new FormData();
    form.append('file', new Blob([makeWav()], { type: 'audio/wav' }), 'e2e.wav');
    form.append('consentId', consent.body.id);
    form.append('format', 'WAV');
    form.append('durationMs', '1000');
    form.append('fileName', 'e2e.wav');
    const clip = await request('POST', '/api/v1/clips', { body: form });
    check('上传 WAV 片段', clip.status === 201 && clip.body.clipId, JSON.stringify(clip.body));

    const submit = await request('POST', '/api/v1/recognitions', {
      body: { inputType: 'RAW_AUDIO', clipId: clip.body.clipId, consentId: consent.body.id }
    });
    check('提交识别任务 202', submit.status === 202, JSON.stringify(submit.body));
    const recognitionId = submit.body.recognitionId;
    let task = null;
    for (let i = 0; i < 60; i += 1) {
      await new Promise((resolve) => setTimeout(resolve, 500));
      const polled = await request('GET', `/api/v1/recognitions/${recognitionId}`);
      task = polled.body;
      if (['SUCCEEDED', 'NO_MATCH', 'FAILED', 'CANCELLED'].includes(task.status)) break;
    }
    check('识别成功且非 Mock', task && task.status === 'SUCCEEDED' && task.providerId === 'audd'
      && task.mock === false && task.candidates.length === 1
      && task.candidates[0].title === '晴天', JSON.stringify(task));
    const candidateId = task.candidates[0].candidateId;

    // ---------------- Flow B (candidate metadata/cover/preview compliance) ----------------
    const enrich = await request('POST', `/api/v1/recognitions/${recognitionId}/candidates/${candidateId}/enrich`, { body: {} });
    check('候选资料补全成功', enrich.status === 200 && enrich.body.matchStatus === 'PARTIAL'
      && /^葉?惠美$|^叶惠美$/.test(enrich.body.metadata.album)
      && /^https:\/\/music\.apple\.com\//.test(enrich.body.metadata.storePageUrl || '')
      && enrich.body.cover.available === true, JSON.stringify(enrich.body));
    const cover = await request('GET', `/api/v1/recognitions/${recognitionId}/candidates/${candidateId}/cover?size=500`, { raw: true });
    check('候选封面返回 JPEG 字节', cover.status === 200
      && (cover.headers.get('content-type') || '').includes('image/jpeg'), `status=${cover.status}`);
    const preview = await request('GET', `/api/v1/recognitions/${recognitionId}/candidates/${candidateId}/preview`);
    check('试听保持默认关闭与合规门禁', preview.status === 200 && preview.body.available === false
      && preview.body.reason === 'TERMS_UNVERIFIED' && preview.body.downloadAllowed === false,
      JSON.stringify(preview.body));

    // confirm -> library
    const confirm = await request('POST', `/api/v1/recognitions/${recognitionId}/confirm`, {
      body: { candidateId, addToLibrary: true }
    });
    check('确认候选并加入曲库', confirm.status === 200 && confirm.body.recordingId
      && confirm.body.addedToLibrary === true, JSON.stringify(confirm.body));
    const recordingId = confirm.body.recordingId;

    const link = await request('POST', `/api/v1/web-contexts/${contextId}/link`, { body: { recordingId } });
    check('网页上下文关联 Recording', link.status === 200 && link.body.recordingId === recordingId);
    const favorite = await request('PUT', `/api/v1/library/recordings/${recordingId}/favorite`);
    check('桌面端收藏歌曲', favorite.status === 200 && favorite.body.favorite === true);
    const favorites = await request('GET', '/api/v1/library/favorites?page=0&size=20');
    check('收藏列表包含歌曲', favorites.status === 200 && favorites.body.totalElements === 1
      && favorites.body.items[0].recording.recordingId === recordingId);
    const detail = await request('GET', `/api/v1/library/recordings/${recordingId}`);
    check('曲库详情包含四层与占位发行', detail.status === 200
      && detail.body.recording.title === '晴天'
      && detail.body.release && /^葉?惠美$|^叶惠美$/.test(detail.body.release.title)
      && detail.body.release.isLocalPlaceholder === true, JSON.stringify(detail.body));
    const linkedContexts = await request('GET', `/api/v1/web-contexts?page=0&size=20&recordingId=${recordingId}`);
    check('可从曲库按 Recording 查看关联网页', linkedContexts.status === 200
      && linkedContexts.body.totalElements === 1
      && linkedContexts.body.items[0].id === contextId
      && linkedContexts.body.items[0].recordingTitle === '晴天'
      && linkedContexts.body.items[0].favorite === true, JSON.stringify(linkedContexts.body));
    const extContexts = await request('GET', '/api/v1/extension/contexts', {
      token: null, headers: { ...extHeaders, 'X-MusicBridge-Extension-Token': extensionToken }
    });
    check('扩展可查看已关联的 MusicBridge 内容', extContexts.status === 200
      && extContexts.body.items[0].recordingId === recordingId
      && extContexts.body.items[0].recordingTitle === '晴天'
      && extContexts.body.items[0].favorite === true, JSON.stringify(extContexts.body));
    const extUnfav = await request('DELETE', `/api/v1/extension/contexts/${contextId}/favorite`, {
      token: null, headers: { ...extHeaders, 'X-MusicBridge-Extension-Token': extensionToken }
    });
    check('扩展快捷取消收藏不删除曲库条目', extUnfav.status === 200 && extUnfav.body.favorite === false);
    const libraryAfterUnfav = await request('GET', `/api/v1/library/recordings/${recordingId}`);
    check('取消收藏后曲库条目保留', libraryAfterUnfav.status === 200);
    await request('PUT', `/api/v1/library/recordings/${recordingId}/favorite`);
    // 确保 Recognition 未因网页上下文产生重复歌曲
    const libraryPage = await request('GET', '/api/v1/library/recordings?page=0&size=20');
    check('网页上下文不创建重复歌曲实体', libraryPage.body.totalElements === 1);
    report.flows.A = 'stub-pass (AudD stub; extension HTTP/desktop modules automated; Windows loopback 实机未验证)';

    // ---------------- Flow C ----------------
    const lyrics = await request('GET', `/api/v1/recordings/${recordingId}/lyrics?language=zh-CN&preferSynced=true`);
    check(`LRCLIB 歌词获取与时间轴解析（${REAL_LRCLIB ? '真实服务' : '桩'}）`, lyrics.status === 200 && lyrics.body.available === true
      && lyrics.body.synced === true && lyrics.body.lines.length >= 2
      && (REAL_LRCLIB ? lyrics.body.lines.some((line) => typeof line.startMs === 'number')
        : lyrics.body.lines[1].startMs === 5500), JSON.stringify(lyrics.body));
    const settingsUpdate = await request('PUT', '/api/v1/settings', {
      body: {
        lyrics: { language: 'zh-CN', preferSynced: true },
        providers: [{ providerId: 'deepl', enabled: true, priority: 200 }],
        translation: { provider: 'deepl', targetLanguage: 'zh-CN', deeplApiKey: 'stub-deepl-key' }
      }
    });
    check('设置翻译 Provider 为 DeepL（桩配置）', settingsUpdate.status === 200
      && settingsUpdate.body.translation.provider === 'deepl'
      && !JSON.stringify(settingsUpdate.body).includes('stub-deepl-key'), JSON.stringify(settingsUpdate.body));
    const translated = await request('POST', `/api/v1/recordings/${recordingId}/lyrics/translate`, {
      body: { targetLanguage: 'en' }
    });
    check('触发翻译并与原文时间轴对齐（DeepL 桩）', translated.status === 200
      && translated.body.available === true && translated.body.kind === 'TRANSLATION'
      && translated.body.lines.length === lyrics.body.lines.length
      && translated.body.lines[0].startMs === lyrics.body.lines[0].startMs
      && translated.body.lines[0].text.startsWith('[译]'), JSON.stringify(translated.body));
    const transliterated = await request('POST', `/api/v1/recordings/${recordingId}/lyrics/transliterate`, { body: {} });
    check('触发音译并与原文行关联', transliterated.status === 200
      && transliterated.body.available === true && transliterated.body.kind === 'TRANSLITERATION'
      && transliterated.body.lines.length === lyrics.body.lines.length
      && translated.body.lines[0].lineNo === transliterated.body.lines[0].lineNo,
      JSON.stringify(transliterated.body));
    stub.state.deeplFail = true;
    const failedTranslate = await request('POST', `/api/v1/recordings/${recordingId}/lyrics/translate`, {
      body: { targetLanguage: 'ja' }
    });
    check('翻译失败时返回明确不可用状态', failedTranslate.status === 200
      && failedTranslate.body.available === false, JSON.stringify(failedTranslate.body));
    const lyricsAfterFail = await request('GET', `/api/v1/recordings/${recordingId}/lyrics`);
    const variantsAfterFail = await request('GET', `/api/v1/recordings/${recordingId}/lyrics/variants?targetLanguage=en`);
    check('翻译失败后原始歌词仍保留', lyricsAfterFail.body.available === true
      && lyricsAfterFail.body.lines.length === lyrics.body.lines.length);
    check('翻译失败后已保存译文变体仍保留', variantsAfterFail.status === 200
      && variantsAfterFail.body.translation && variantsAfterFail.body.translation.available === true);
    stub.state.deeplFail = false;
    report.flows.C = REAL_LRCLIB
      ? 'partial-real (LRCLIB real; DeepL stub; icu4j transliteration real local)'
      : 'stub-pass (LRCLIB/DeepL stub; icu4j transliteration real local)';

    // ---------------- Flow D ----------------
    const sources = await request('GET', `/api/v1/recordings/${recordingId}/sources`);
    check('查询真实来源能力（Internet Archive 桩）', sources.status === 200
      && sources.body.downloadAvailable === true
      && sources.body.downloadSources.length >= 1
      && sources.body.downloadSources[0].license === 'CC BY 4.0'
      && sources.body.capabilities.some((item) => item.capability === 'PREVIEW' && item.available === false),
      JSON.stringify(sources.body));
    const sourceId = sources.body.downloadSources[0].sourceId;

    // 使用真实桌面端 DownloadManager + LocalMusicService 模块完成落盘、校验与本地关联
    const originalLoad = Module._load;
    Module._load = function (requestName, ...rest) {
      if (requestName === 'electron') {
        return { app: { getPath: () => tmpRoot }, BrowserWindow: function BrowserWindow() {}, dialog: {}, shell: {} };
      }
      return originalLoad.call(this, requestName, ...rest);
    };
    const { LocalMusicStore } = require(path.join(ROOT, 'musicbridge-desktop', 'dist-electron', 'local-music-store.js'));
    const { LocalMusicService } = require(path.join(ROOT, 'musicbridge-desktop', 'dist-electron', 'local-music.js'));
    const { DownloadManager } = require(path.join(ROOT, 'musicbridge-desktop', 'dist-electron', 'downloads.js'));
    const { RecognitionClient } = require(path.join(ROOT, 'musicbridge-desktop', 'dist-electron', 'recognitions.js'));
    Module._load = originalLoad;

    const musicDir = path.join(tmpRoot, 'music');
    const localStore = new LocalMusicStore(path.join(tmpRoot, 'user-data'));
    const localMusic = new LocalMusicService(localStore, musicDir, () => {});
    const clientStore = { get: () => ({ apiBaseUrl: baseUrl, requestTimeoutMs: 5000 }) };
    const authStub = { getAccessToken: () => sessionToken, invalidateSession: () => {} };
    const client = new RecognitionClient(clientStore, authStub, () => {});
    const events = [];
    const manager = new DownloadManager({
      store: clientStore,
      auth: authStub,
      client,
      localMusic,
      localStore,
      log: () => {},
      onUpdate: (event) => { events.push(event); }
    });
    const started = await manager.start(recordingId, sourceId, '晴天', ['周杰伦']);
    check('桌面端创建并启动下载任务', started.ok && started.started === true, JSON.stringify(started));
    for (let i = 0; i < 100 && !events.some((event) => event.phase === 'SAVED' || event.phase === 'FAILED'); i += 1) {
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
    const saved = events.find((event) => event.phase === 'SAVED');
    check('下载完成并保存到本地目录', Boolean(saved) && fs.existsSync(saved.localFile.filePath)
      && saved.localFile.sizeBytes === AUDIO_BYTES.length, JSON.stringify(events));
    const taskId = started.task.taskId;
    const taskAfter = await request('GET', `/api/v1/downloads/${taskId}`);
    check('后端下载任务状态已完成（桌面端回报）', taskAfter.status === 200 && taskAfter.body.status === 'COMPLETED',
      JSON.stringify(taskAfter.body));
    const listed = await request('GET', '/api/v1/downloads?page=0&size=20');
    check('下载任务列表可查看', listed.status === 200 && listed.body.items.length >= 1);
    const filesForRecording = localMusic.listFiles(recordingId);
    check('本地文件关联到 Recording', filesForRecording.ok && filesForRecording.files.length === 1
      && filesForRecording.files[0].status === 'OK' && filesForRecording.files[0].format === 'MP3',
      JSON.stringify(filesForRecording));
    const fileId = filesForRecording.files[0].id;
    const localPath = filesForRecording.files[0].filePath;
    const originalSize = filesForRecording.files[0].sizeBytes;
    // 文件变化与丢失检测
    fs.appendFileSync(localPath, Buffer.from([0]));
    const modified = localMusic.listFiles(recordingId).files[0];
    check('本地文件变化检测为 MODIFIED', modified.status === 'MODIFIED');
    fs.truncateSync(localPath, originalSize);
    fs.unlinkSync(localPath);
    const missing = localMusic.listFiles(recordingId).files[0];
    check('本地文件丢失检测为 MISSING', missing.status === 'MISSING');
    // 移除关联不删除曲库条目
    const removed = await localMusic.removeFile(fileId, false);
    check('移除本地文件关联', removed.ok === true, JSON.stringify(removed));
    const libraryStill = await request('GET', `/api/v1/library/recordings/${recordingId}`);
    const favoritesStill = await request('GET', '/api/v1/library/favorites?page=0&size=20');
    check('移除本地关联不误删曲库内容', libraryStill.status === 200 && favoritesStill.body.totalElements === 1);
    report.flows.D = 'stub-pass (Internet Archive stub; real desktop DownloadManager/LocalMusicService file validation; real archive.org live probe not required)';

    // ---------------- Flow E ----------------
    const aiDefault = await request('POST', '/api/v1/lyrics-drafts', {
      body: { recordingId, theme: '雨夜归途', targetLanguage: 'zh-CN' }
    });
    check('AI 歌词生成默认关闭时后端拒绝', aiDefault.status === 403
      && aiDefault.body.code === 'AI_FEATURE_DISABLED', JSON.stringify(aiDefault.body));
    const originalLyricsBefore = await request('GET', `/api/v1/recordings/${recordingId}/lyrics`);
    const originalVariantsBefore = await request('GET', `/api/v1/recordings/${recordingId}/lyrics/variants?targetLanguage=en`);
    const enableAi = await request('PUT', '/api/v1/settings', {
      body: {
        lyrics: { language: 'zh-CN', preferSynced: true },
        providers: [{ providerId: 'deepl', enabled: true, priority: 200 }],
        translation: { provider: 'deepl', targetLanguage: 'zh-CN' },
        aiLyrics: {
          enabled: true,
          baseUrl: `http://127.0.0.1:${stub.port}/openai`,
          model: 'stub-model',
          apiKey: 'stub-openai-key'
        }
      }
    });
    check('用户主动启用 AI 草稿并配置兼容模型服务（桩）', enableAi.status === 200
      && enableAi.body.aiLyrics.enabled === true
      && enableAi.body.aiLyrics.providerReady === true
      && !JSON.stringify(enableAi.body).includes('stub-openai-key'), JSON.stringify(enableAi.body));
    const draft = await request('POST', '/api/v1/lyrics-drafts', {
      body: {
        recordingId, theme: '雨夜归途的原创故事', targetLanguage: 'zh-CN',
        mood: '安静', style: '民谣', structure: '主歌/副歌'
      }
    });
    check('生成 AI 原创歌词草稿并带 AI_DRAFT 标识', draft.status === 201
      && draft.body.type === 'AI_DRAFT' && draft.body.status === 'DRAFT'
      && draft.body.content.includes('原创歌词草稿第一行'), JSON.stringify(draft.body));
    const draftId = draft.body.draftId;
    const edited = await request('PATCH', `/api/v1/lyrics-drafts/${draftId}`, {
      body: { content: '编辑后的原创歌词草稿' }
    });
    check('编辑 AI 草稿', edited.status === 200 && edited.body.content === '编辑后的原创歌词草稿');
    const draftList = await request('GET', `/api/v1/lyrics-drafts?page=0&size=20&recordingId=${recordingId}`);
    check('草稿列表可查看', draftList.status === 200 && draftList.body.totalElements === 1);
    const deleted = await request('DELETE', `/api/v1/lyrics-drafts/${draftId}`);
    check('删除 AI 草稿 204', deleted.status === 204);
    const draftGone = await request('GET', `/api/v1/lyrics-drafts/${draftId}`);
    check('删除后草稿不存在', draftGone.status === 404);
    const originalLyricsAfter = await request('GET', `/api/v1/recordings/${recordingId}/lyrics`);
    const originalVariantsAfter = await request('GET', `/api/v1/recordings/${recordingId}/lyrics/variants?targetLanguage=en`);
    check('AI 草稿不影响原始歌词', JSON.stringify(originalLyricsBefore.body.lines) === JSON.stringify(originalLyricsAfter.body.lines));
    check('AI 草稿不影响翻译/音译变体',
      JSON.stringify(originalVariantsBefore.body.translation?.lines) === JSON.stringify(originalVariantsAfter.body.translation?.lines));
    report.flows.E = 'stub-pass (OpenAI-compatible stub; real model key not available)';

    // ---------------- config/status + security checks ----------------
    const serviceStatus = await request('GET', '/api/v1/settings/service-status');
    check('服务状态接口显示数据库/试听/Argos/扩展配对且不泄露密钥',
      serviceStatus.status === 200 && serviceStatus.body.database.status === 'UP'
      && serviceStatus.body.preview.enabled === false
      && serviceStatus.body.extensionPairingConfigured === true
      && !JSON.stringify(serviceStatus.body).includes('stub-'), JSON.stringify(serviceStatus.body));
    const settingsGet = await request('GET', '/api/v1/settings');
    const settingsJson = JSON.stringify(settingsGet.body);
    check('设置读取不回显任何密钥', settingsGet.status === 200
      && !settingsJson.includes('stub-deepl-key')
      && !settingsJson.includes('stub-openai-key')
      && !settingsJson.includes('"apiKey"')
      && !settingsJson.includes('"deeplApiKey"'));
    const finalContexts = await request('GET', `/api/v1/web-contexts?page=0&size=20`);
    check('网页上下文保持独立且未写入歌曲标题', finalContexts.status === 200
      && finalContexts.body.totalElements === 1
      && finalContexts.body.items[0].pageTitle === '网页视频标题（非歌曲名）'
      && finalContexts.body.items[0].recordingTitle === '晴天');

    report.stubCalls = { ...stub.state };
    report.passed = report.checks.every((item) => item.passed);
    console.log(JSON.stringify(report, null, 2));
  } finally {
    backend.kill('SIGTERM');
    await new Promise((resolve) => setTimeout(resolve, 500));
    try { backend.kill('SIGKILL'); } catch { /* ignore */ }
    stub.server.close();
    logStream.end();
    const evidenceDir = path.join(ROOT, 'evidence', 'm8');
    fs.mkdirSync(evidenceDir, { recursive: true });
    fs.writeFileSync(path.join(evidenceDir, 'm8-e2e-report.json'), `${JSON.stringify(report, null, 2)}\n`);
    if (fs.existsSync(logPath) && report.passed) {
      fs.copyFileSync(logPath, path.join(evidenceDir, 'm8-e2e-backend.log'));
    }
    if (report.passed) {
      fs.rmSync(tmpRoot, { recursive: true, force: true });
    }
  }
}

main().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
