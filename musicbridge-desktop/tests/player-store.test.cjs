const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const store = require('../dist-electron/player-store.js');

test('播放器进度存储：订阅通知、去重、外部控制注册与歌词时间轴联动判断', () => {
  store.publishPlayerProgress({
    recordingId: null, kind: null, status: 'IDLE', currentTime: 0, duration: 0, message: ''
  });
  let calls = 0;
  const off = store.subscribePlayerProgress(() => { calls += 1; });

  store.publishPlayerProgress({ recordingId: 'rec-1', kind: 'LOCAL', status: 'PLAYING', currentTime: 1.25, duration: 3 });
  assert.equal(calls, 1);
  assert.equal(store.getPlayerProgress().currentTime, 1.25);

  // 相同快照不重复通知
  store.publishPlayerProgress({ recordingId: 'rec-1', kind: 'LOCAL', status: 'PLAYING', currentTime: 1.25, duration: 3 });
  assert.equal(calls, 1);

  const progress = store.getPlayerProgress();
  assert.equal(store.isPlayerLinkedToRecording('rec-1', progress), true);
  assert.equal(store.isPlayerLinkedToRecording('rec-2', progress), false);
  assert.equal(store.isPlayerLinkedToRecording('rec-1', { ...progress, status: 'ENDED' }), false);
  assert.equal(store.isPlayerLinkedToRecording('rec-1', { ...progress, status: 'ERROR' }), false);
  assert.equal(store.isPlayerLinkedToRecording('rec-1', { ...progress, status: 'PAUSED' }), true);

  // 歌词时间轴位置：联动时取真实播放进度，非联动时取手动进度，并限制在时间轴范围内
  assert.equal(store.resolveTimelinePositionMs(true, 1.5, 9999, 3000), 1500);
  assert.equal(store.resolveTimelinePositionMs(true, 4.2, 0, 3000), 3000);
  assert.equal(store.resolveTimelinePositionMs(false, 1.5, 800, 3000), 800);
  assert.equal(store.resolveTimelinePositionMs(false, 1.5, -5, 3000), 0);

  let toggled = 0;
  let seeked = null;
  store.registerPlayerControls({
    toggle: () => { toggled += 1; },
    seek: (seconds) => { seeked = seconds; }
  });
  assert.equal(store.requestPlayerToggle(), true);
  assert.equal(toggled, 1);
  assert.equal(store.requestPlayerSeek(2.5), true);
  assert.equal(seeked, 2.5);
  assert.equal(store.requestPlayerSeek(Number.NaN), false);

  store.registerPlayerControls({ toggle: null, seek: null });
  assert.equal(store.requestPlayerToggle(), false);
  assert.equal(store.requestPlayerSeek(1), false);

  off();
  store.publishPlayerProgress({ status: 'IDLE', recordingId: null, kind: null, currentTime: 0, duration: 0, message: '' });
  assert.equal(calls, 1);
});

test('30 秒在线试听片段不与完整歌曲歌词时间轴联动', () => {
  const progress = {
    recordingId: 'rec-1', kind: 'ONLINE', status: 'PLAYING',
    currentTime: 3, duration: 30, message: ''
  };
  assert.equal(store.isPlayerLinkedToRecording('rec-1', progress), false);
  assert.equal(store.isOnlinePreviewActive('rec-1', progress), true);
  assert.equal(store.isOnlinePreviewActive('rec-2', progress), false);
  assert.equal(store.isOnlinePreviewActive('rec-1', { ...progress, status: 'ENDED' }), false);
  assert.equal(store.isPlayerLinkedToRecording('rec-1', { ...progress, kind: 'LOCAL' }), true);
});

test('歌词页面与播放器联动接线：跟随真实进度、支持拖动与播放暂停控制', () => {
  const root = path.join(__dirname, '..');
  const viewer = fs.readFileSync(path.join(root, 'src', 'components', 'LyricsViewer.tsx'), 'utf-8');
  assert.match(viewer, /useSyncExternalStore\([\s\S]*subscribePlayerProgress/);
  assert.match(viewer, /isPlayerLinkedToRecording\(recordingId, playerProgress\)/);
  assert.match(viewer, /requestPlayerSeek\(valueMs \/ 1000\)/);
  assert.match(viewer, /requestPlayerToggle\(\)/);
  assert.match(viewer, /歌词时间轴已与底部播放器同步/);
  assert.match(viewer, /isOnlinePreviewActive\(recordingId, playerProgress\)/);
  assert.match(viewer, /当前播放的是 iTunes 30 秒试听片段/);
  assert.doesNotMatch(viewer, /当前无音频播放引擎/);
  const player = fs.readFileSync(path.join(root, 'src', 'components', 'PlayerBar.tsx'), 'utf-8');
  assert.match(player, /publishPlayerProgress\(/);
  assert.match(player, /registerPlayerControls\(/);
});
