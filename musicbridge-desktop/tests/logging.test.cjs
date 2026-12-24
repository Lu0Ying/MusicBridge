const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {
  resolveLogDir,
  createLogger,
  safeAppendFile,
  safeWriteFile,
  evidencePath
} = require('../dist-electron/logging.js');

const tempRoots = [];

function makeTempRoot() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mb-log-test-'));
  tempRoots.push(root);
  return root;
}

/** 用一个同名文件占位，让该路径上的 mkdir 必然失败（模拟目录不可创建） */
function blockPath(target) {
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, 'blocked', 'utf-8');
}

test.after(() => {
  for (const root of tempRoots) {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('日志目录①：正常目录可创建，日志写入文件', () => {
  const root = makeTempRoot();
  const dir = path.join(root, 'logs');
  const errors = [];
  const resolved = resolveLogDir([{ label: 'primary', dir }], (message) => errors.push(message));
  assert.equal(resolved, dir);
  assert.equal(fs.existsSync(dir), true);
  assert.deepEqual(errors, []);

  const logger = createLogger(resolved, 'desktop-main.log');
  assert.equal(logger.file, path.join(dir, 'desktop-main.log'));
  logger.log('hello');
  assert.match(fs.readFileSync(logger.file, 'utf-8'), /hello/);
});

test('日志目录②：第一级失败时降级到第二级', () => {
  const root = makeTempRoot();
  const blocked = path.join(root, 'userData-logs');
  blockPath(blocked);
  const fallback = path.join(root, 'electron-logs');
  const errors = [];
  const resolved = resolveLogDir(
    [
      { label: 'userData/logs', dir: blocked },
      { label: 'app.getPath(logs)', dir: fallback }
    ],
    (message) => errors.push(message)
  );
  assert.equal(resolved, fallback);
  assert.equal(fs.existsSync(fallback), true);
  assert.equal(errors.length, 1);
  assert.match(errors[0], /userData\/logs/);
});

test('日志目录③：前两级失败时降级到临时目录', () => {
  const root = makeTempRoot();
  const first = path.join(root, 'userData-logs');
  const second = path.join(root, 'electron-logs');
  blockPath(first);
  blockPath(second);
  const temp = path.join(root, 'MusicBridge-logs');
  const errors = [];
  const resolved = resolveLogDir(
    [
      { label: 'userData/logs', dir: first },
      { label: 'app.getPath(logs)', dir: second },
      { label: 'temp', dir: temp }
    ],
    (message) => errors.push(message)
  );
  assert.equal(resolved, temp);
  assert.equal(errors.length, 2);
});

test('日志目录④：全部失败时返回 null，日志退化为 stderr 且不抛异常', () => {
  const root = makeTempRoot();
  const candidates = ['a', 'b', 'c'].map((name) => ({ label: name, dir: path.join(root, name) }));
  for (const candidate of candidates) {
    blockPath(candidate.dir);
  }
  const errors = [];
  const resolved = resolveLogDir(candidates, (message) => errors.push(message));
  assert.equal(resolved, null);
  assert.equal(errors.length, 3);

  const stderr = [];
  const originalError = console.error;
  console.error = (message) => stderr.push(String(message));
  try {
    const logger = createLogger(resolved, 'desktop-main.log');
    assert.equal(logger.file, null);
    assert.doesNotThrow(() => logger.log('无文件日志模式'));
  } finally {
    console.error = originalError;
  }
  assert.equal(stderr.length, 1);
  assert.match(stderr[0], /无文件日志模式/);
});

test('日志目录⑤：证据目录不可写时写入返回失败且不抛异常', () => {
  const root = makeTempRoot();
  // 目录位置被同名文件占住：任何写入都会失败
  const blocked = path.join(root, 'evidence');
  blockPath(blocked);
  const errors = [];
  const file = evidencePath(blocked, 'probe-latest.json');
  assert.equal(file, path.join(blocked, 'probe-latest.json'));

  assert.doesNotThrow(() => safeWriteFile(file, '{}', (message) => errors.push(message)));
  assert.equal(safeWriteFile(file, '{}', (message) => errors.push(message)), false);
  assert.doesNotThrow(() => safeAppendFile(file, 'x', (message) => errors.push(message)));
  assert.equal(errors.length, 3);

  // 没有可用目录时直接静默跳过，不产生错误也不抛异常
  assert.equal(evidencePath(null, 'probe-latest.json'), null);
  assert.doesNotThrow(() => safeAppendFile(null, 'x'));
  assert.equal(safeWriteFile(null, 'x'), false);
});
