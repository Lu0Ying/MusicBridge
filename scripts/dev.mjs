import { spawn, spawnSync } from 'node:child_process';
import { createWriteStream, existsSync, mkdirSync, readFileSync } from 'node:fs';
import net from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const backendDir = join(root, 'musicbridge-backend');
const desktopDir = join(root, 'musicbridge-desktop');
const envFile = join(backendDir, '.env');
const backendUrl = 'http://127.0.0.1:18080';
const isWindows = process.platform === 'win32';

function parseEnvFile(file) {
  const values = {};
  for (const rawLine of readFileSync(file, 'utf-8').split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) {
      continue;
    }
    const index = line.indexOf('=');
    if (index <= 0) {
      continue;
    }
    const key = line.slice(0, index).trim();
    let value = line.slice(index + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
    }
    values[key] = value;
  }
  return values;
}

function fail(message) {
  console.error(`\n[MusicBridge] ${message}\n`);
  process.exit(1);
}

function tcpReachable(host, port, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const socket = net.connect({ host, port });
    const timer = setTimeout(() => {
      socket.destroy();
      resolve(false);
    }, timeoutMs);
    socket.once('connect', () => {
      clearTimeout(timer);
      socket.destroy();
      resolve(true);
    });
    socket.once('error', () => {
      clearTimeout(timer);
      resolve(false);
    });
  });
}

async function backendReady() {
  try {
    const response = await fetch(`${backendUrl}/ready`, { signal: AbortSignal.timeout(2500) });
    return response.ok;
  } catch {
    return false;
  }
}

function mysqlHostPort(env) {
  const url = env.MYSQL_URL;
  if (url) {
    const match = url.match(/^jdbc:mysql:\/\/([^/:?]+)(?::(\d+))?/i);
    if (match) {
      return { host: match[1], port: Number(match[2] ?? 3306) };
    }
  }
  return { host: '127.0.0.1', port: 3306 };
}

function killTree(child) {
  if (!child?.pid) {
    return true;
  }
  if (isWindows) {
    const result = spawnSync('taskkill', ['/PID', String(child.pid), '/T', '/F'], {
      windowsHide: true,
      stdio: 'ignore'
    });
    if (result.error) {
      console.error(`[MusicBridge] 结束子进程 pid=${child.pid} 失败：${result.error.message}`);
      return false;
    }
    // taskkill 返回 128 通常表示进程已退出，不视为清理失败
    if (result.status !== 0 && result.status !== 128) {
      console.error(`[MusicBridge] 结束子进程 pid=${child.pid} 返回 ${result.status}，请检查是否仍有残留进程`);
      return false;
    }
    return true;
  }
  try {
    child.kill('SIGTERM');
    return true;
  } catch (error) {
    console.error(`[MusicBridge] 结束子进程 pid=${child.pid} 失败：${error instanceof Error ? error.message : String(error)}`);
    return false;
  }
}

if (!existsSync(envFile)) {
  fail('未找到 musicbridge-backend/.env。请复制 musicbridge-backend/.env.example 为 .env 并填写本机 MySQL 密码后重试。');
}
if (!existsSync(join(backendDir, isWindows ? 'mvnw.cmd' : 'mvnw'))) {
  fail('未找到后端 Maven Wrapper（musicbridge-backend/mvnw.cmd），请确认项目完整。');
}
if (!existsSync(join(desktopDir, 'node_modules'))) {
  fail('桌面端依赖尚未安装，请先在 musicbridge-desktop 目录执行 npm install。');
}

let env;
try {
  env = parseEnvFile(envFile);
} catch (error) {
  fail(`读取 musicbridge-backend/.env 失败：${error instanceof Error ? error.message : String(error)}`);
}

const { host, port } = mysqlHostPort(env);
const mysqlOk = await tcpReachable(host, port);
if (!mysqlOk) {
  fail(`未检测到本机 MySQL（${host}:${port}）。请先启动 MySQL 8.4 服务，然后重新运行 npm run dev。`);
}
console.log(`[MusicBridge] 已检测到 MySQL：${host}:${port}`);

let backendChild = null;
let backendLog = null;
let desktopChild = null;
let shuttingDown = false;
let backendStartedHere = false;

async function stopBackend() {
  if (backendChild) {
    killTree(backendChild);
    backendChild = null;
  }
  if (backendLog) {
    backendLog.end();
    backendLog = null;
  }
}

function shutdown(code) {
  if (shuttingDown) {
    return;
  }
  shuttingDown = true;
  if (desktopChild) {
    killTree(desktopChild);
    desktopChild = null;
  }
  if (backendStartedHere) {
    console.log('\n[MusicBridge] 正在停止后端…');
    stopBackend();
  }
  setTimeout(() => process.exit(code), 300);
}

if (await backendReady()) {
  console.log('[MusicBridge] 检测到 18080 端口已有就绪的后端，直接复用。');
} else {
  mkdirSync(join(root, 'evidence', 'dev'), { recursive: true });
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const logPath = join(root, 'evidence', 'dev', `backend-${stamp}.log`);
  backendLog = createWriteStream(logPath, { flags: 'a' });
  console.log(`[MusicBridge] 启动后端（Maven Wrapper），日志：${logPath}`);

  const command = isWindows ? 'mvnw.cmd' : './mvnw';
  const args = ['-q', 'spring-boot:run'];
  // 显式环境变量优先于 .env，便于临时切换数据库或端口（不改变默认本地配置）
  const childEnv = { ...env, ...process.env };
  backendChild = spawn(command, args, {
    cwd: backendDir,
    env: childEnv,
    shell: isWindows,
    windowsHide: true
  });
  backendStartedHere = true;

  backendChild.on('error', (error) => {
    backendLog?.write(`[spawn error] ${error.message}\n`);
    fail(`启动后端失败：${error.message}。请确认已安装 Java 21 并可通过 mvnw 运行。`);
  });
  backendChild.on('exit', (code) => {
    if (!shuttingDown && backendStartedHere) {
      backendLog?.write(`[exit] code=${code ?? 'null'}\n`);
    }
  });
  const forward = (chunk, stream) => {
    const text = chunk.toString();
    backendLog?.write(text);
    stream.write(text);
  };
  backendChild.stdout?.on('data', (chunk) => forward(chunk, process.stdout));
  backendChild.stderr?.on('data', (chunk) => forward(chunk, process.stderr));

  const startedAt = Date.now();
  let lastNotice = 0;
  while (Date.now() - startedAt < 300000) {
    if (await backendReady()) {
      console.log(`[MusicBridge] 后端已就绪（${((Date.now() - startedAt) / 1000).toFixed(1)}s）`);
      break;
    }
    if (backendChild?.exitCode !== null && backendChild?.exitCode !== undefined) {
      const tail = readFileSync(logPath, 'utf-8').trim().split(/\r?\n/).slice(-12).join('\n');
      fail(`后端进程提前退出（code=${backendChild.exitCode}）。\n最近日志：\n${tail}\n\n` +
        '常见原因：MySQL 未启动、账号密码与 musicbridge-backend/.env 不一致、Java 版本低于 21。');
    }
    if (Date.now() - lastNotice > 15000) {
      lastNotice = Date.now();
      console.log(`[MusicBridge] 等待后端就绪… 如卡在数据库连接，请检查 MySQL 账号密码（musicbridge-backend/.env）`);
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  if (!(await backendReady())) {
    const tail = existsSync(logPath)
      ? readFileSync(logPath, 'utf-8').trim().split(/\r?\n/).slice(-12).join('\n')
      : '';
    await stopBackend();
    fail(`后端在 300 秒内未就绪。最近日志：\n${tail}\n\n请检查 MySQL 是否运行、Java 是否为 21。`);
  }
}

process.on('SIGINT', () => shutdown(130));
process.on('SIGTERM', () => shutdown(143));

console.log('[MusicBridge] 启动桌面端开发模式…');
const desktopEnv = { ...process.env };
// 若从以 Electron 为宿主的终端启动，避免继承 ELECTRON_RUN_AS_NODE 导致桌面端被当作普通 Node 运行
delete desktopEnv.ELECTRON_RUN_AS_NODE;
desktopChild = spawn('npm', ['run', 'dev'], {
  cwd: desktopDir,
  env: desktopEnv,
  shell: true,
  stdio: 'inherit',
  windowsHide: false
});
desktopChild.on('error', (error) => {
  console.error(`[MusicBridge] 启动桌面端失败：${error.message}`);
  shutdown(1);
});
desktopChild.on('exit', (code) => {
  shutdown(code ?? 0);
});
