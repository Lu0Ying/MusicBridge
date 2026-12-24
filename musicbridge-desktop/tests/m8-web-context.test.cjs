const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { RecognitionClient } = require('../dist-electron/recognitions.js');
const { ConfigStore } = require('../dist-electron/config.js');
const {
  readLogTail,
  writePidFile,
  clearPidFile,
  cleanupStaleBackend,
  matchesBackendCommandLine
} = require('../dist-electron/backend.js');

const CONTEXT_ID = '11111111-1111-4111-8111-111111111111';
const RECORDING_ID = '22222222-2222-4222-8222-222222222222';

const contextJson = (overrides = {}) => ({
  id: CONTEXT_ID,
  pageTitle: '示例视频',
  pageUrl: 'https://example.com/watch?v=1',
  pageOrigin: 'https://example.com',
  videoTitle: '视频标题',
  playbackPositionMs: 12345,
  capturedAt: '2026-12-24T11:00:00Z',
  recordingId: null,
  recordingTitle: null,
  favorite: false,
  createdAt: '2026-12-24T11:00:01Z',
  updatedAt: '2026-12-24T11:00:01Z',
  ...overrides
});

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

test('M8 客户端：网页上下文列表/详情/关联/解除关联与服务状态解析', async () => {
  const { client, calls } = makeClient((url, method) => {
    if (url.includes('/api/v1/web-contexts?page=0&size=20&recordingId=')) {
      return new Response(JSON.stringify({
        items: [contextJson({ recordingId: RECORDING_ID, recordingTitle: '晴天', favorite: true })],
        page: 0, size: 20, totalElements: 1, totalPages: 1
      }), { status: 200 });
    }
    if (url.endsWith(`/api/v1/web-contexts/${CONTEXT_ID}`) && method === 'GET') {
      return new Response(JSON.stringify(contextJson()), { status: 200 });
    }
    if (url.endsWith(`/api/v1/web-contexts/${CONTEXT_ID}/link`) && method === 'POST') {
      return new Response(JSON.stringify(contextJson({ recordingId: RECORDING_ID, recordingTitle: '晴天' })), { status: 200 });
    }
    if (url.endsWith(`/api/v1/web-contexts/${CONTEXT_ID}/link`) && method === 'DELETE') {
      return new Response(JSON.stringify(contextJson()), { status: 200 });
    }
    if (url.endsWith('/api/v1/extension-pairing') && method === 'GET') {
      return new Response(JSON.stringify({
        token: 'pair-token-1', boundUserId: 'local-user',
        extensionEndpoint: { available: true, statusPath: 'GET /api/v1/extension/status' }
      }), { status: 200 });
    }
    if (url.endsWith('/api/v1/extension-pairing/regenerate') && method === 'POST') {
      return new Response(JSON.stringify({
        token: 'pair-token-2', boundUserId: 'local-user',
        extensionEndpoint: { available: true, statusPath: 'GET /api/v1/extension/status' }
      }), { status: 200 });
    }
    if (url.endsWith('/api/v1/settings/service-status')) {
      return new Response(JSON.stringify({
        backend: 'UP',
        database: { status: 'UP', detail: '数据库可连接' },
        preview: { enabled: false, detail: '试听默认关闭', complianceDetail: '未确认' },
        argosModel: { available: false, reason: 'ARGOS_NOT_INSTALLED', detail: 'argostranslate 未安装',
          sampleSourceLanguage: 'en', sampleTargetLanguage: 'zh-CN' },
        extensionPairingConfigured: true,
        checkedAt: '2026-12-24T11:00:00Z'
      }), { status: 200 });
    }
    return new Response('{}', { status: 404 });
  });

  const list = await client.listWebContexts(0, 20, RECORDING_ID);
  assert.equal(list.ok, true);
  assert.equal(list.page.items[0].recordingTitle, '晴天');
  assert.equal(list.page.items[0].favorite, true);
  const got = await client.getWebContext(CONTEXT_ID);
  assert.equal(got.context.pageOrigin, 'https://example.com');
  assert.equal(got.context.playbackPositionMs, 12345);
  const linked = await client.linkWebContext(CONTEXT_ID, RECORDING_ID);
  assert.equal(linked.context.recordingId, RECORDING_ID);
  assert.equal(calls.find((call) => call.method === 'POST' && call.url.endsWith('/link')).body.recordingId, RECORDING_ID);
  const unlinked = await client.unlinkWebContext(CONTEXT_ID);
  assert.equal(unlinked.context.recordingId, null);

  const pairing = await client.getExtensionPairing();
  assert.equal(pairing.pairing.token, 'pair-token-1');
  const regenerated = await client.regenerateExtensionPairing();
  assert.equal(regenerated.pairing.token, 'pair-token-2');
  const status = await client.getServiceStatus();
  assert.equal(status.status.database.status, 'UP');
  assert.equal(status.status.preview.enabled, false);
  assert.equal(status.status.argosModel.available, false);
});

test('M8 客户端：非法 UUID 在本地拒绝，401 使会话失效，错误可反馈', async () => {
  let fetchCount = 0;
  const { client, auth } = makeClient(() => {
    fetchCount += 1;
    return new Response(JSON.stringify({ code: 'UNAUTHENTICATED', message: '登录已失效' }), { status: 401 });
  });
  const invalid = await client.linkWebContext('bad-id', RECORDING_ID);
  assert.equal(invalid.ok, false);
  assert.equal(invalid.error.kind, 'VALIDATION_FAILED');
  assert.equal(fetchCount, 0);
  const invalidFilter = await client.listWebContexts(0, 20, 'bad-id');
  assert.equal(invalidFilter.error.kind, 'VALIDATION_FAILED');
  const unauthorized = await client.listWebContexts(0, 20, null);
  assert.equal(unauthorized.unauthorized, true);
  assert.equal(auth.invalidated, true);
});

test('M8 配置：@userData 环境文件路径与首次启动模板创建不覆盖已有配置', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-config-'));
  const userData = path.join(root, 'user-data');
  fs.mkdirSync(userData, { recursive: true });
  const store = new ConfigStore(root, userData);
  const config = {
    apiBaseUrl: 'http://127.0.0.1:18080',
    healthPath: '/health',
    readyPath: '/ready',
    requestTimeoutMs: 8000,
    healthRefreshMs: 5000,
    backend: {
      cwd: '../../backend',
      command: 'java',
      args: ['-jar', 'musicbridge-backend.jar'],
      envFile: '@userData/backend.env.json',
      startupTimeoutMs: 120000
    }
  };
  const envPath = store.resolveEnvFile(config);
  assert.equal(envPath, path.join(userData, 'backend.env.json'));
  const created = store.ensureEnvTemplate(config, { MB_PROFILE: 'mvp', MYSQL_PASSWORD: '' });
  assert.equal(created, envPath);
  assert.equal(JSON.parse(fs.readFileSync(envPath, 'utf-8')).MB_PROFILE, 'mvp');
  fs.writeFileSync(envPath, '{"MYSQL_PASSWORD":"user-secret"}');
  assert.equal(store.ensureEnvTemplate(config, { MB_PROFILE: 'mvp' }), null);
  assert.equal(JSON.parse(fs.readFileSync(envPath, 'utf-8')).MYSQL_PASSWORD, 'user-secret');
  fs.rmSync(root, { recursive: true, force: true });
});

test('M8 进程管理：日志摘要截断、PID 文件清理与残留后端进程回收', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-backend-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const logFile = path.join(dir, 'run.log');
  fs.writeFileSync(logFile, 'line1\n'.repeat(10) + `错误原因 ${'x'.repeat(300)}\n`);
  const tail = readLogTail(logFile, 40);
  assert.ok(tail.startsWith('错误原因'));
  assert.ok(tail.endsWith('…'));

  const pidFile = path.join(dir, 'backend.pid');
  writePidFile(pidFile, 999999);
  assert.equal(JSON.parse(fs.readFileSync(pidFile, 'utf-8')).pid, 999999);
  clearPidFile(pidFile);
  assert.equal(fs.existsSync(pidFile), false);

  if (process.platform === 'linux') {
    const child = spawn(process.execPath, ['-e', 'setTimeout(() => {}, 30000)', 'musicbridge-backend'],
      { detached: true, stdio: 'ignore' });
    child.unref();
    writePidFile(pidFile, child.pid);
    const messages = [];
    cleanupStaleBackend(pidFile, (message) => messages.push(message));
    assert.match(messages.join('\n'), /残留的后端进程/);
    assert.equal(fs.existsSync(pidFile), false);
    // 给进程树一点时间退出
    await new Promise((resolve) => setTimeout(resolve, 200));
    let alive = true;
    try {
      process.kill(child.pid, 0);
    } catch {
      alive = false;
    }
    assert.equal(alive, false);
  }
});

test('退出清理：只识别带 musicbridge-backend 标识的命令行', () => {
  assert.equal(matchesBackendCommandLine('java  -jar musicbridge-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=mvp'), true);
  assert.equal(matchesBackendCommandLine('D:\Java\jdk-21\bin\java.exe -jar musicbridge-backend-0.1.0-SNAPSHOT.jar'), true);
  assert.equal(matchesBackendCommandLine('-Dmaven.multiModuleProjectDirectory=C:\proj\musicbridge-backend spring-boot:run'), true);
  assert.equal(matchesBackendCommandLine('C:\Java\jdk-21\bin\java.exe -version'), false);
  assert.equal(matchesBackendCommandLine('java -jar other-app-1.0.jar'), false);
  assert.equal(matchesBackendCommandLine(''), false);
});
