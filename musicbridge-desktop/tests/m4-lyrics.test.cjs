const test = require('node:test');
const assert = require('node:assert/strict');
const { RecognitionClient } = require('../dist-electron/recognitions.js');
const timeline = require('../dist-electron/lyrics-timeline.js');

function makeClient(responseBody, calls) {
  const store = { get: () => ({ apiBaseUrl: 'http://127.0.0.1:18080', requestTimeoutMs: 1000 }) };
  const auth = { getAccessToken: () => 'token-1', invalidated: false, invalidateSession() { this.invalidated = true; } };
  const client = new RecognitionClient(store, auth, () => {});
  global.fetch = async (url, options) => {
    calls.push({ url, method: options.method });
    return new Response(JSON.stringify(responseBody), { status: 200 });
  };
  return { client, auth };
}

test('M4 歌词客户端：请求路径/查询参数与结构化行解析', async () => {
  const calls = [];
  const { client } = makeClient({
    available: true,
    recordingId: '22222222-2222-4222-8222-222222222222',
    lyricsId: 'lyrics-1',
    source: 'lrclib',
    sourceRecordId: '100',
    language: 'zh-CN',
    plainText: '普通歌词',
    synced: true,
    lines: [
      { lineNo: 1, startMs: 0, endMs: null, text: '故事的小黄花' },
      { lineNo: 2, startMs: 3000, endMs: null, text: '从出生那年就飘着' }
    ],
    reason: null,
    detail: null,
    retryAfterSeconds: null
  }, calls);

  const outcome = await client.getLyrics('22222222-2222-4222-8222-222222222222', 'zh-CN', true);
  assert.equal(outcome.ok, true);
  assert.equal(outcome.lyrics.available, true);
  assert.equal(outcome.lyrics.synced, true);
  assert.equal(outcome.lyrics.lines.length, 2);
  assert.equal(outcome.lyrics.lines[1].startMs, 3000);
  assert.equal(calls[0].method, 'GET');
  assert.equal(
    calls[0].url,
    'http://127.0.0.1:18080/api/v1/recordings/22222222-2222-4222-8222-222222222222/lyrics?language=zh-CN&preferSynced=true'
  );
});

test('M4 歌词客户端：无歌词/不可用响应与非法行解析', async () => {
  const calls = [];
  const { client } = makeClient({
    available: false,
    recordingId: '22222222-2222-4222-8222-222222222222',
    lyricsId: null,
    source: null,
    sourceRecordId: null,
    language: null,
    plainText: null,
    synced: false,
    lines: [],
    reason: 'NO_LYRICS',
    detail: '未找到匹配歌词',
    retryAfterSeconds: null
  }, calls);
  const outcome = await client.getLyrics('22222222-2222-4222-8222-222222222222');
  assert.equal(outcome.ok, true);
  assert.equal(outcome.lyrics.available, false);
  assert.equal(outcome.lyrics.reason, 'NO_LYRICS');
  assert.equal(outcome.lyrics.plainText, null);

  const invalid = await client.getLyrics('not-a-uuid');
  assert.equal(invalid.ok, false);
  assert.equal(invalid.error.kind, 'VALIDATION_FAILED');
});

test('M4 歌词时间轴：播放进度对应行、边界与重复时间戳', () => {
  const lines = [
    { startMs: 0, text: 'A' },
    { startMs: 3000, text: 'B' },
    { startMs: 3000, text: 'B2' },
    { startMs: 6500, text: 'C' }
  ];
  assert.equal(timeline.findActiveLyricIndex([], 0), -1);
  assert.equal(timeline.findActiveLyricIndex(lines, -1), -1);
  assert.equal(timeline.findActiveLyricIndex(lines, 0), 0);
  assert.equal(timeline.findActiveLyricIndex(lines, 2999), 0);
  assert.equal(timeline.findActiveLyricIndex(lines, 3000), 2);
  assert.equal(timeline.findActiveLyricIndex(lines, 6499), 2);
  assert.equal(timeline.findActiveLyricIndex(lines, 6500), 3);
  assert.equal(timeline.findActiveLyricIndex(lines, 999999), 3);
});

test('M4 歌词时间轴：总时长优先歌曲时长并支持兜底', () => {
  const lines = [{ startMs: 0, text: 'A' }, { startMs: 10000, text: 'B' }];
  assert.equal(timeline.lyricsTimelineEndMs(lines, 269000), 269000);
  assert.equal(timeline.lyricsTimelineEndMs(lines, null), 15000);
  assert.equal(timeline.lyricsTimelineEndMs([], 120000), 120000);
  assert.equal(timeline.lyricsTimelineEndMs([], null), 0);
  assert.equal(timeline.lyricsTimelineEndMs(lines, 5000), 11000);
});
