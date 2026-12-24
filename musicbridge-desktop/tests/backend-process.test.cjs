const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const {
  buildBackendSpawnPlan,
  resolveJarArgument,
  writePidFile,
  cleanupStaleBackend,
  matchesBackendCommandLine,
  queryProcessCommandLine,
  parseJavaHome,
  resolveJavaExecutable
} = require('../dist-electron/backend.js');

test('进程启动计划：java 直接 spawn 并注入实例令牌，批处理才使用 shell', () => {
  const win = buildBackendSpawnPlan(
    { command: 'java', args: ['-jar', 'musicbridge-backend.jar'] }, 'win32', 'token-1');
  assert.equal(win.shell, false);
  assert.equal(win.detached, true);
  assert.equal(win.instanceToken, 'token-1');
  assert.deepEqual(win.args, [
    '-Dmusicbridge.managed.instance=token-1', '-jar', 'musicbridge-backend.jar'
  ]);

  const full = buildBackendSpawnPlan(
    { command: 'C:\\Java\\bin\\java.exe', args: ['-jar', 'x.jar'] }, 'win32', 't2');
  assert.equal(full.shell, false);
  assert.equal(full.detached, true);
  assert.equal(full.instanceToken, 't2');

  const bat = buildBackendSpawnPlan(
    { command: 'mvnw.cmd', args: ['-q', 'spring-boot:run'] }, 'win32', 't3');
  assert.equal(bat.shell, true);
  assert.equal(bat.detached, true);
  assert.equal(bat.instanceToken, null);
  assert.deepEqual(bat.args, ['-q', 'spring-boot:run']);

  const linux = buildBackendSpawnPlan(
    { command: 'java', args: ['-jar', 'x.jar'] }, 'linux', 't4');
  assert.equal(linux.shell, false);
  assert.equal(linux.detached, true);
});

test('jar 路径解析：相对路径转为绝对路径，已绝对路径保持不变', () => {
  const cwd = path.join(os.tmpdir(), 'mb-cwd');
  const args = resolveJarArgument(
    ['-jar', 'musicbridge-backend-0.1.0-SNAPSHOT.jar', '--x=1'], cwd);
  assert.equal(args[1], path.resolve(cwd, 'musicbridge-backend-0.1.0-SNAPSHOT.jar'));
  assert.equal(args[2], '--x=1');
  const abs = path.join(cwd, 'a.jar');
  assert.equal(resolveJarArgument(['-jar', abs], cwd)[1], abs);
});

test('命令行匹配：带实例令牌时必须同时匹配令牌，不同实例不误判', () => {
  const token = '11111111-2222-3333-4444-555555555555';
  const ours = `java -Dmusicbridge.managed.instance=${token} -jar C:\\pkg\\backend\\musicbridge-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=mvp`;
  assert.equal(matchesBackendCommandLine(ours, token), true);
  assert.equal(matchesBackendCommandLine(ours, 'other-token'), false);
  assert.equal(matchesBackendCommandLine(
    'java -Dmusicbridge.managed.instance=other -jar C:\\other\\musicbridge-backend.jar', token), false);
  assert.equal(matchesBackendCommandLine('java -jar other-app.jar', token), false);
  // 兼容旧 PID 文件（无令牌）仍按后端标识识别
  assert.equal(matchesBackendCommandLine(ours), true);
});

test('java.home 解析：从 -XshowSettings 输出提取真实 JDK 目录', () => {
  const sample = [
    'Property settings:',
    '    java.home = D:\\Java\\jdk-21',
    '    java.io.tmpdir = C:\\Users\\x\\AppData\\Local\\Temp\\',
    '    java.version = 21.0.5'
  ].join('\n');
  assert.equal(parseJavaHome(sample), 'D:\\Java\\jdk-21');
  assert.equal(parseJavaHome('no java home here'), null);
  assert.equal(parseJavaHome(''), null);
});

test('java 启动器解析：PATH 中的 java 最终指向真实可执行文件', () => {
  // 非 java 命令原样返回
  assert.equal(resolveJavaExecutable('node'), 'node');
  const resolved = resolveJavaExecutable('java');
  assert.equal(typeof resolved, 'string');
  assert.ok(resolved.length > 0);
  if (resolved !== 'java') {
    assert.ok(fs.existsSync(resolved), `解析出的 java 路径应存在：${resolved}`);
    assert.match(resolved.toLowerCase(), /java(w)?(\.exe)?$/);
  }
});

test('残留回收：PID 文件记录进程已退出时，按实例令牌定位并清理同令牌孤儿进程', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-backend-orphan-token-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const token = `mb-orphan-token-${Date.now()}-${Math.floor(Math.random() * 1e6)}`;
  const orphan = spawn(process.execPath, [
    '-e', 'setTimeout(() => {}, 60000)',
    'musicbridge-backend',
    `-Dmusicbridge.managed.instance=${token}`
  ], { detached: true, stdio: 'ignore' });
  orphan.unref();
  t.after(() => {
    try {
      process.kill(orphan.pid);
    } catch {
      // 已退出
    }
  });

  // 用已退出的进程 PID 模拟“记录 PID 已不存在”
  const dead = spawn(process.execPath, ['-e', '0'], { stdio: 'ignore' });
  await new Promise((resolve) => dead.once('exit', resolve));
  const pidFile = path.join(dir, 'backend.pid');
  writePidFile(pidFile, dead.pid, { instanceToken: token, shell: false, command: 'java' });

  const messages = [];
  cleanupStaleBackend(pidFile, (message) => messages.push(message));
  assert.match(messages.join('\n'), /发现同一实例令牌的残留后端/);
  assert.equal(fs.existsSync(pidFile), false);

  const deadline = Date.now() + 5000;
  let alive = true;
  while (Date.now() < deadline) {
    const query = queryProcessCommandLine(orphan.pid);
    if (!query.ok || query.commandLine === null) {
      alive = false;
      break;
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  assert.equal(alive, false);
});

test('残留回收：令牌不一致不误杀并保留现场，令牌一致才结束进程', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-backend-orphan-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const pidFile = path.join(dir, 'backend.pid');
  const token = 'mb-test-token-1';
  // 用带后端标识与实例令牌的独立 Node 进程模拟实际 Java 后端
  const child = spawn(process.execPath, [
    '-e', 'setTimeout(() => {}, 60000)',
    'musicbridge-backend',
    `-Dmusicbridge.managed.instance=${token}`
  ], { detached: true, stdio: 'ignore' });
  child.unref();
  t.after(() => {
    try {
      process.kill(child.pid);
    } catch {
      // 已退出
    }
  });

  writePidFile(pidFile, child.pid, { instanceToken: token, shell: false, command: 'node' });
  const record = JSON.parse(fs.readFileSync(pidFile, 'utf-8'));
  assert.equal(record.pid, child.pid);
  assert.equal(record.instanceToken, token);

  // 令牌不一致（模拟其他 MusicBridge 实例或 PID 复用）：不得结束进程，保留 PID 文件
  const otherFile = path.join(dir, 'other.pid');
  writePidFile(otherFile, child.pid, { instanceToken: 'different-token' });
  const skipMessages = [];
  cleanupStaleBackend(otherFile, (message) => skipMessages.push(message));
  assert.match(skipMessages.join('\n'), /跳过清理并保留 PID 文件/);
  assert.equal(fs.existsSync(otherFile), true);
  const queryAfterSkip = queryProcessCommandLine(child.pid);
  assert.equal(queryAfterSkip.ok, true);
  assert.notEqual(queryAfterSkip.commandLine, null);

  // 令牌一致：结束进程并清理 PID 文件
  const messages = [];
  cleanupStaleBackend(pidFile, (message) => messages.push(message));
  assert.match(messages.join('\n'), /发现上次残留的后端进程/);
  assert.equal(fs.existsSync(pidFile), false);
  const deadline = Date.now() + 3000;
  let alive = true;
  while (Date.now() < deadline) {
    const query = queryProcessCommandLine(child.pid);
    if (!query.ok || query.commandLine === null) {
      alive = false;
      break;
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  assert.equal(alive, false);
});
