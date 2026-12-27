const test = require('node:test');
const assert = require('node:assert/strict');
const policy = require('../dist-electron/recognition-policy.js');
const { CAPTURE_DURATION_MS: WAV_DURATION_MS } = require('../dist-electron/capture/wav.js');

const ready = { backendReady: true, authenticated: true };
const down = { backendReady: false, authenticated: true };

test('1. 后端未启动时：选择/预检可用，上传与识曲等操作不可用', () => {
  assert.equal(policy.canSelectClip(), true);
  assert.equal(policy.canCreateConsent(down, false, false), false);
  assert.equal(
    policy.canUpload({
      ...down,
      busy: false,
      clipBusy: false,
      consentActive: true,
      selectionAccepted: true
    }),
    false
  );
  assert.equal(
    policy.canSubmitRecognition({
      ...down,
      submitting: false,
      polling: false,
      clipId: 'a',
      consentId: 'b'
    }),
    false
  );
  assert.equal(policy.canQueryTask(down, 'a', false), false);
  assert.equal(policy.canRefreshLibrary(down, false), false);
  assert.equal(
    policy.canConfirmCandidate({
      backendReady: false,
      status: 'SUCCEEDED',
      providerId: 'audd',
      selectedCandidateId: 'c1',
      confirming: false,
      alreadyConfirmed: false
    }),
    false
  );
});

test('2. 后端就绪时：原有上传与识曲闭环门禁放行', () => {
  assert.equal(policy.canCreateConsent(ready, false, false), true);
  assert.equal(
    policy.canUpload({
      ...ready,
      busy: false,
      clipBusy: false,
      consentActive: true,
      selectionAccepted: true
    }),
    true
  );
  assert.equal(
    policy.canSubmitRecognition({
      ...ready,
      submitting: false,
      polling: false,
      clipId: 'a',
      consentId: 'b'
    }),
    true
  );
  assert.equal(policy.canQueryTask(ready, 'a', false), true);
  assert.equal(policy.canRefreshLibrary(ready, false), true);
});

test('3. 操作期间后端断开：已有任务会标记为陈旧，不显示为当前成功', () => {
  assert.equal(policy.shouldShowStaleRecognition(false, true), true);
  assert.equal(policy.shouldShowStaleRecognition(true, true), false);
  assert.equal(policy.shouldShowStaleLibrary(false, true), true);
  assert.equal(policy.shouldShowStaleLibrary(true, true), false);
  assert.equal(policy.canQueryTask(down, 'task-id', false), false);
});

test('4. Mock 候选识别：providerId 前缀判定为 Mock', () => {
  assert.equal(policy.isMockProvider('mock-recognition'), true);
  assert.equal(policy.isMockProvider('mock-'), true);
  assert.equal(policy.isMockProvider('audd'), false);
  assert.equal(policy.isMockProvider(null), false);
});

test('5. Mock 候选禁止确认入库', () => {
  assert.equal(
    policy.canConfirmCandidate({
      backendReady: true,
      status: 'SUCCEEDED',
      providerId: 'mock-recognition',
      selectedCandidateId: 'c1',
      confirming: false,
      alreadyConfirmed: false
    }),
    false
  );
});

test('6. 真实 Provider 候选不受 Mock 限制', () => {
  assert.equal(
    policy.canConfirmCandidate({
      backendReady: true,
      status: 'SUCCEEDED',
      providerId: 'audd',
      selectedCandidateId: 'c1',
      confirming: false,
      alreadyConfirmed: false
    }),
    true
  );
  assert.equal(
    policy.canConfirmCandidate({
      backendReady: true,
      status: 'SUCCEEDED',
      providerId: null,
      selectedCandidateId: 'c1',
      confirming: false,
      alreadyConfirmed: false
    }),
    true
  );
});

test('7. 网络恢复后可以重新查询已有任务', () => {
  assert.equal(policy.shouldRestoreRecognition(down, false), false);
  assert.equal(policy.shouldRestoreRecognition(ready, false), true);
  assert.equal(policy.shouldRestoreRecognition(ready, true), false);
  assert.equal(policy.canQueryTask(ready, 'existing-task-id', false), true);
  assert.equal(policy.canRefreshLibrary(ready, false), true);
});

test('8. 采集进度按 10 秒时长计算，与音频电平无关', () => {
  assert.equal(policy.CAPTURE_DURATION_MS, 10000);
  assert.equal(policy.CAPTURE_DURATION_MS, WAV_DURATION_MS);
  assert.equal(policy.captureProgressPercent(0), 0);
  assert.equal(policy.captureProgressPercent(5000), 50);
  assert.equal(policy.captureProgressPercent(10002), 100);
  assert.equal(policy.captureProgressPercent(15000), 100);
  assert.equal(policy.captureProgressPercent(null), 0);
  assert.equal(policy.captureProgressPercent(Number.NaN), 0);
});

test('9. ACRCloud 配置状态单一口径，不出现已勾选与未启用矛盾', () => {
  const base = {
    configReady: false,
    enabled: false,
    missingConfigItems: [],
    accessKeyConfigured: false,
    accessSecretConfigured: false,
    hostTyped: 'identify-cn-north-1.acrcloud.cn'
  };
  const incomplete = policy.describeAcrCloudStatus(base);
  assert.equal(incomplete.badge, '配置不完整 · 未启用');
  assert.equal(incomplete.enableAllowed, false);
  assert.deepEqual(incomplete.missingItems, ['access-key', 'access-secret']);
  assert.match(incomplete.hint, /缺少：access-key、access-secret/);
  assert.doesNotMatch(incomplete.hint, /尚未配置完整：$/);

  const typedUnsaved = policy.describeAcrCloudStatus({
    ...base,
    accessKeyTyped: 'typed-key',
    accessSecretTyped: 'typed-secret'
  });
  assert.equal(typedUnsaved.enableAllowed, false);
  assert.deepEqual(typedUnsaved.missingItems, []);
  assert.match(typedUnsaved.hint, /保存设置/);

  const readyInput = {
    ...base,
    configReady: true,
    enabled: false,
    missingConfigItems: [],
    accessKeyConfigured: true,
    accessSecretConfigured: true
  };
  const readyOff = policy.describeAcrCloudStatus(readyInput);
  assert.equal(readyOff.badge, '配置就绪 · 未启用');
  assert.equal(readyOff.enableAllowed, true);

  const readyOn = policy.describeAcrCloudStatus({ ...readyInput, enabled: true });
  assert.equal(readyOn.badge, '配置就绪 · 已启用');
  assert.equal(readyOn.enableAllowed, true);
});
