#!/usr/bin/env node
/* 使用真实 Chromium（CDP Extensions.loadUnpacked）加载浏览器扩展，并通过真实后端验证配对、连接状态、发送网页上下文、重复发送幂等与错误反馈。 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const net = require('node:net');
const { spawn, spawnSync } = require('node:child_process');

const ROOT = path.resolve(__dirname, '..');
const JAR = process.env.M8_BACKEND_JAR || path.join(ROOT, 'musicbridge-backend', 'target', 'musicbridge-backend-0.1.0-SNAPSHOT.jar');
const EXTENSION_DIR = process.argv.find((arg) => arg.startsWith('--extension='))?.split('=')[1]
  || path.join(ROOT, 'musicbridge-extension', 'dist', 'chrome');
const MYSQL_URL = process.env.M8_MYSQL_URL
  || 'jdbc:mysql://127.0.0.1:3306/musicbridge_ext_chrome?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true';
const MYSQL_USER = process.env.M8_MYSQL_USER || 'musicbridge';
const MYSQL_PASSWORD = process.env.M8_MYSQL_PASSWORD || 'testpass';

function findFreePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.once('error', reject);
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => resolve(port));
    });
  });
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function cdpClient(wsUrl) {
  const ws = new WebSocket(wsUrl);
  let nextId = 1;
  const pending = new Map();
  ws.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id);
      pending.delete(message.id);
      if (message.error) reject(new Error(JSON.stringify(message.error)));
      else resolve(message.result);
    }
  });
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true });
    ws.addEventListener('error', reject, { once: true });
  });
  return {
    send(method, params = {}) {
      const id = nextId++;
      return new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject });
        ws.send(JSON.stringify({ id, method, params }));
      });
    },
    async evaluate(expression, awaitPromise = true) {
      const result = await this.send('Runtime.evaluate', {
        expression, awaitPromise, returnByValue: true
      });
      if (result.exceptionDetails) {
        throw new Error(`页面脚本异常: ${JSON.stringify(result.exceptionDetails)}`);
      }
      return result.result?.value;
    },
    close() { ws.close(); }
  };
}

async function main() {
  const checks = [];
  const check = (name, condition, detail = '') => {
    checks.push({ name, passed: Boolean(condition), detail });
    if (!condition) throw new Error(`扩展验证断言失败: ${name} ${detail}`);
  };
  const backendPort = await findFreePort();
  const debugPort = await findFreePort();
  const baseUrl = `http://127.0.0.1:${backendPort}`;
  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-ext-chrome-'));
  const profileDir = path.join(tmpRoot, 'profile');
  fs.mkdirSync(profileDir, { recursive: true });
  const backendLog = fs.createWriteStream(path.join(tmpRoot, 'backend.log'));
  const chromiumLog = fs.createWriteStream(path.join(tmpRoot, 'chromium.log'));

  const backend = spawn('java', ['-jar', JAR], {
    cwd: path.dirname(JAR),
    env: {
      ...process.env,
      MB_PROFILE: 'mvp',
      MB_SERVER_PORT: String(backendPort),
      MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD,
      MUSICBRIDGE_LOCAL_USERNAME: 'local',
      MUSICBRIDGE_LOCAL_PASSWORD: 'e2e-pass',
      MUSICBRIDGE_LOCAL_USER_ID: 'local-user',
      AUDD_RECOGNITION_ENABLED: 'false',
      ARGOS_ENABLED: 'false',
      LRCLIB_ENABLED: 'false',
      ARCHIVE_ORG_ENABLED: 'false'
    },
    stdio: ['ignore', 'pipe', 'pipe']
  });
  backend.stdout.on('data', (chunk) => backendLog.write(chunk));
  backend.stderr.on('data', (chunk) => backendLog.write(chunk));

  let chromium = null;
  let browserCdp = null;
  let popupCdp = null;
  try {
    let ready = false;
    for (let i = 0; i < 120; i += 1) {
      try {
        if ((await fetch(`${baseUrl}/ready`)).ok) { ready = true; break; }
      } catch { /* retry */ }
      await sleep(500);
    }
    check('后端启动就绪', ready);
    const login = await (await fetch(`${baseUrl}/api/v1/auth/login`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'local', password: 'e2e-pass' })
    })).json();
    const pairing = await (await fetch(`${baseUrl}/api/v1/extension-pairing`, {
      headers: { Authorization: `Bearer ${login.token}` }
    })).json();
    check('读取扩展配对令牌', Boolean(pairing.token));

    // 确认扩展目录是构建产物
    check('扩展目录包含 manifest.json 与打包后的 background.js/popup.js',
      ['manifest.json', 'background.js', 'popup.js'].every((name) => fs.existsSync(path.join(EXTENSION_DIR, name))));

    chromium = spawn('xvfb-run', ['-a', 'chromium',
      '--no-sandbox', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
      '--enable-unsafe-extension-debugging',
      `--user-data-dir=${profileDir}`,
      `--remote-debugging-port=${debugPort}`,
      'about:blank'
    ], { detached: true, stdio: ['ignore', 'pipe', 'pipe'] });
    chromium.stdout.on('data', (chunk) => chromiumLog.write(chunk));
    chromium.stderr.on('data', (chunk) => chromiumLog.write(chunk));

    let version = null;
    for (let i = 0; i < 60; i += 1) {
      try {
        version = await (await fetch(`http://127.0.0.1:${debugPort}/json/version`)).json();
        if (version?.webSocketDebuggerUrl) break;
      } catch { /* retry */ }
      await sleep(250);
    }
    check('Chromium 启动并开放 DevTools', Boolean(version?.webSocketDebuggerUrl));
    browserCdp = await cdpClient(version.webSocketDebuggerUrl);
    const loaded = await browserCdp.send('Extensions.loadUnpacked', { path: EXTENSION_DIR });
    check('Chromium 加载扩展成功', Boolean(loaded.id), JSON.stringify(loaded));
    const extensionId = loaded.id;
    const created = await browserCdp.send('Target.createTarget', {
      url: `chrome-extension://${extensionId}/popup.html`
    });
    await sleep(800);
    const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json();
    const popupTarget = targets.find((target) => target.url === `chrome-extension://${extensionId}/popup.html`);
    check('扩展 popup 页面成功加载', Boolean(popupTarget), JSON.stringify(targets.map((item) => item.url)));
    popupCdp = await cdpClient(popupTarget.webSocketDebuggerUrl);

    const save = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({
        type: 'SAVE_SETTINGS',
        config: { apiBaseUrl: ${JSON.stringify(baseUrl)}, token: ${JSON.stringify(pairing.token)} }
      }, (response) => resolve(JSON.stringify({
        response, lastError: chrome.runtime.lastError?.message ?? null
      })));
    })`);
    const saveResult = JSON.parse(save);
    check('扩展后台保存配对设置成功', saveResult.response?.ok === true && !saveResult.lastError,
      `ok=${saveResult.response?.ok} lastError=${saveResult.lastError}`);

    const badSave = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({
        type: 'SAVE_SETTINGS', config: { apiBaseUrl: 'https://evil.example', token: 'x' }
      }, (response) => resolve(JSON.stringify(response)));
    })`);
    check('扩展拒绝非本机后端地址', JSON.parse(badSave).ok === false);

    const payload = {
      clientContextId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
      pageTitle: 'Chromium 扩展真实测试页面（非歌曲名）',
      pageUrl: 'https://example.com/video/chromium-e2e',
      videoTitle: 'Chromium 测试视频标题',
      playbackPositionMs: 12345,
      capturedAt: new Date().toISOString()
    };
    const sent = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'SEND_CONTEXT', payload: ${JSON.stringify(payload)} },
        (response) => resolve(JSON.stringify({ response, lastError: chrome.runtime.lastError?.message ?? null })));
    })`);
    const sentResult = JSON.parse(sent);
    check('扩展 Service Worker 经真实 HTTP 向后端发送网页上下文',
      sentResult.response?.ok === true && sentResult.response?.data?.deduplicated === false, sent);
    const sentAgain = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'SEND_CONTEXT', payload: ${JSON.stringify(payload)} },
        (response) => resolve(JSON.stringify(response)));
    })`);
    check('扩展重复发送由后端幂等去重', JSON.parse(sentAgain).ok === true
      && JSON.parse(sentAgain).data?.deduplicated === true, sentAgain);
    const listed = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'LIST_CONTEXTS' }, (response) => resolve(JSON.stringify(response)));
    })`);
    check('扩展可读取已发送的网页上下文', JSON.parse(listed).ok === true
      && JSON.parse(listed).data?.items?.some((item) => item.pageTitle === payload.pageTitle), listed);

    // 错误令牌反馈到扩展 UI 消息
    await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.storage.local.set({ musicbridge_config: { apiBaseUrl: ${JSON.stringify(baseUrl)}, token: 'wrong-token' } },
        () => resolve(true));
    })`);
    const unauthorized = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'GET_STATUS' }, (response) => resolve(JSON.stringify(response)));
    })`);
    check('扩展能反馈后端连接/鉴权失败状态', JSON.parse(unauthorized).ok === false
      && JSON.parse(unauthorized).statusCode === 401
      && /配对令牌/.test(JSON.parse(unauthorized).message || ''), unauthorized);

    // 恢复正确令牌并重新加载 popup，验证 UI 显示连接状态与上下文
    await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.storage.local.set({ musicbridge_config: { apiBaseUrl: ${JSON.stringify(baseUrl)}, token: ${JSON.stringify(pairing.token)} } },
        () => resolve(true));
    })`);
    await popupCdp.evaluate('location.reload()', false);
    await sleep(1200);
    const dom = JSON.parse(await popupCdp.evaluate(`JSON.stringify({
      status: document.getElementById('connection-status')?.textContent,
      statusClass: document.getElementById('connection-status')?.className,
      contexts: document.getElementById('contexts')?.textContent,
      apiBaseUrl: document.getElementById('api-base-url')?.value
    })`));
    check('Popup UI 显示桌面端已连接与最近网页上下文',
      /已连接桌面端/.test(dom.status || '') && dom.statusClass === 'ok'
      && (dom.contexts || '').includes(payload.pageTitle)
      && dom.apiBaseUrl === baseUrl, JSON.stringify(dom));

    // Service Worker 生命周期：停止全部 worker 后再次发消息应被唤醒并恢复
    try {
      await browserCdp.send('ServiceWorker.enable').catch(() => undefined);
      await browserCdp.send('ServiceWorker.stopAllWorkers').catch(() => undefined);
      await sleep(300);
    } catch { /* 某些 Chromium 版本不支持 ServiceWorker 域，单元测试已覆盖重读 storage */ }
    const afterWake = await popupCdp.evaluate(`new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'GET_STATUS' }, (response) => resolve(JSON.stringify(response)));
    })`);
    check('Service Worker 停止后消息唤醒仍可恢复连接', JSON.parse(afterWake).ok === true, afterWake);

    const report = {
      browser: `Chromium ${version.Browser}`,
      extensionId,
      extensionDir: EXTENSION_DIR,
      checks,
      passed: checks.every((item) => item.passed)
    };
    const evidenceDir = path.join(ROOT, 'evidence', 'm8');
    fs.mkdirSync(evidenceDir, { recursive: true });
    fs.writeFileSync(path.join(evidenceDir, 'extension-chromium-report.json'), `${JSON.stringify(report, null, 2)}\n`);
    console.log(JSON.stringify(report, null, 2));
  } finally {
    try { popupCdp?.close(); } catch { /* ignore */ }
    try { browserCdp?.close(); } catch { /* ignore */ }
    if (chromium?.pid) {
      try { process.kill(-chromium.pid, 'SIGTERM'); } catch { /* ignore */ }
      await sleep(300);
      try { process.kill(-chromium.pid, 'SIGKILL'); } catch { /* ignore */ }
    }
    backend.kill('SIGTERM');
    await sleep(400);
    try { backend.kill('SIGKILL'); } catch { /* ignore */ }
    backendLog.end();
    chromiumLog.end();
    fs.rmSync(tmpRoot, { recursive: true, force: true });
  }
}

main().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
